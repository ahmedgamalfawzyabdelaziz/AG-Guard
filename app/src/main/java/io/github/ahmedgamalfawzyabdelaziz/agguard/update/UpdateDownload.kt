package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * App-scoped update download. It deliberately outlives any single
 * screen: navigating away must not cancel the download or lose its
 * progress, so the work runs on its own thread and the UI only
 * observes [state]. Only an explicit [cancel] stops it; partial
 * segment files stay on disk so a later start resumes them.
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
        data class Ready(val version: String, val apk: File) : State
        data class Failed(val version: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val cancelled = AtomicBoolean(false)
    private val lock = Any()
    private var worker: Thread? = null

    /** Idempotent: a running/ready download of [info] is kept as is. */
    fun start(context: Context, info: UpdateInfo) {
        synchronized(lock) {
            if (shouldKeep(_state.value, info.version)) return
            cancelled.set(false)
            _state.value = State.Running(info.version, 0, -1, 0)
            val appContext = context.applicationContext
            worker = Thread({
                try {
                    val apk = AppUpdater.downloadAndVerify(
                        appContext, info,
                        isCancelled = { cancelled.get() },
                    ) { done, total, speed ->
                        if (!cancelled.get()) {
                            _state.value =
                                State.Running(info.version, done, total, speed)
                        }
                    }
                    _state.value = if (cancelled.get()) State.Idle
                    else State.Ready(info.version, apk)
                } catch (e: Exception) {
                    // Explicit cancel keeps partial files for resume
                    // and is not a failure to report.
                    _state.value = if (cancelled.get()) State.Idle
                    else State.Failed(info.version)
                }
            }, "agguard-update-download").apply { isDaemon = true; start() }
        }
    }

    /** The only way a download stops before finishing. */
    fun cancel() {
        cancelled.set(true)
        if (_state.value is State.Running) _state.value = State.Idle
    }

    /** Pure decision, unit-tested: starting again must not restart. */
    internal fun shouldKeep(current: State, version: String): Boolean =
        (current is State.Running && current.version == version) ||
            (current is State.Ready && current.version == version)
}
