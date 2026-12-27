package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * App-scoped update download. It deliberately outlives any single
 * screen: navigating away must not cancel the download or lose its
 * progress, so the work runs on its own thread and the UI only
 * observes [state]. Only an explicit [cancel] stops it; partial
 * segment files stay on disk so a later start resumes them.
 *
 * Cancel-then-start-immediately is generation-guarded: each start
 * and each cancel bumps the generation, a worker only writes files
 * through [guardedWrite] for its own generation (checked and
 * written atomically under the same lock start/cancel take), and
 * only the current generation may publish state. A cancelled
 * worker that wakes up late therefore cannot write into the new
 * download's segment/.part files or overwrite its progress — the
 * two downloads can never corrupt each other.
 */
object UpdateDownload {

    sealed interface State {
        data object Idle : State
        data class Running(
            val version: String,
            val downloaded: Long,
            val total: Long,
            val speedBytesPerSec: Long,
        ) : State
        data class Ready(
            val version: String,
            val apk: File,
            val variant: String = "",
        ) : State
        data class Failed(val version: String, val failure: UpdateFailure) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val generation = AtomicLong(0)
    private val lock = Any()
    private var worker: Thread? = null

    /** Idempotent: a running/ready download of [info] is kept as is. */
    fun start(context: Context, info: UpdateInfo) {
        synchronized(lock) {
            if (shouldKeep(_state.value, info.version)) return
            // A new download attempt supersedes any stored failure.
            UpdateChecker.clearFailure(context)
            val gen = generation.incrementAndGet()
            _state.value = State.Running(info.version, 0, -1, 0)
            val appContext = context.applicationContext
            worker = Thread({
                try {
                    val apk = AppUpdater.downloadAndVerify(
                        appContext, info,
                        isCancelled = { generation.get() != gen },
                        guardedWrite = { write -> guardedWrite(gen, write) },
                    ) { done, total, speed ->
                        if (generation.get() == gen) {
                            _state.value =
                                State.Running(info.version, done, total, speed)
                        }
                    }
                    synchronized(lock) {
                        if (generation.get() == gen) {
                            _state.value =
                                State.Ready(info.version, apk, info.variant)
                        }
                    }
                } catch (e: Exception) {
                    // Explicit cancel keeps partial files for resume
                    // and is not a failure to report. A superseded
                    // generation publishes nothing at all.
                    val failure = AppUpdater.classify(e)
                    synchronized(lock) {
                        if (generation.get() == gen) {
                            UpdateChecker.recordFailure(
                                appContext, "download", failure,
                                toVersion = info.version,
                                variant = info.variant,
                                httpCode = AppUpdater.httpCodeOf(e),
                            )
                            _state.value = State.Failed(info.version, failure)
                        }
                    }
                }
            }, "agguard-update-download").apply { isDaemon = true; start() }
        }
    }

    /**
     * Restores a Ready state after process death (e.g. killed
     * while the system installer was open) from the verified
     * APK still in the update cache, for the version an
     * unresolved install attempt or a stored install failure
     * points at. No network, no auto-launch: the caller still
     * judges the attempt and the stored failure blocks any
     * auto-launch, so this only brings back the manual install
     * button the failure text refers to. Does nothing unless
     * idle and the cached file re-verifies.
     */
    fun restoreReadyIfVerified(context: Context) {
        synchronized(lock) {
            if (_state.value != State.Idle) return
        }
        val pendingTo = UpdateChecker.pendingInstallTo(context)
        val failureTo = UpdateChecker.persistedFailureTo(context)
            .takeIf {
                isInstallFailure(UpdateChecker.persistedFailure(context))
            }
        val version = pendingTo ?: failureTo ?: return
        val variant = if (pendingTo != null) {
            UpdateChecker.pendingInstallVariant(context)
        } else {
            UpdateChecker.persistedFailureVariant(context)
        }
        val apk = AppUpdater.verifiedCachedApk(context, version)
            ?: return
        synchronized(lock) {
            if (_state.value == State.Idle) {
                _state.value = State.Ready(version, apk, variant)
            }
        }
    }

    /**
     * Runs [write] only while [gen] is still the current
     * generation, atomically against cancel/start: either the
     * write completes before the generation moves, or it never
     * happens. Returns false when superseded.
     */
    internal fun guardedWrite(gen: Long, write: () -> Unit): Boolean =
        synchronized(lock) {
            if (generation.get() != gen) {
                false
            } else {
                write()
                true
            }
        }

    /** Current generation, for tests of the guard above. */
    internal fun currentGeneration(): Long = generation.get()

    /** Drops a Ready/Failed state (e.g. the verified file was
     *  cleared from cache) so the update can be downloaded again. */
    fun reset() {
        synchronized(lock) {
            generation.incrementAndGet()
            _state.value = State.Idle
        }
    }

    /** The only way a download stops before finishing. */
    fun cancel() {
        synchronized(lock) {
            // Bump first: the old worker is superseded before the
            // UI shows Idle, so an immediate start can never revive
            // it (the shared-boolean bug this replaces).
            generation.incrementAndGet()
            if (_state.value is State.Running) _state.value = State.Idle
        }
    }

    /** Pure decision, unit-tested: starting again must not restart. */
    internal fun shouldKeep(current: State, version: String): Boolean =
        (current is State.Running && current.version == version) ||
            (current is State.Ready && current.version == version)
}
