package io.github.ahmedgamalfawzyabdelaziz.agguard.update

/**
 * Why an update check/download/install failed, in terms the UI can
 * turn into one plain sentence plus a next step. Internal exception
 * messages never reach the user; only this reason does. The same
 * reason code is what diagnostics records (aggregate only: no
 * URLs, hosts, or queries).
 */
enum class UpdateFailure {
    NETWORK, HTTP, TOO_LARGE, BAD_RELEASE, CHECKSUM,
    SIGNER_MISMATCH, NOT_NEWER, UNREADABLE_APK, STORAGE,
    INSTALL_LAUNCH, INSTALL_NOT_COMPLETED, UNSUPPORTED_ABI, UNKNOWN,
}

/** Carries an [UpdateFailure] (and HTTP status class source code). */
class UpdateException(
    val failure: UpdateFailure,
    val httpCode: Int = 0,
    message: String = failure.name,
) : Exception(message)

/** Numeric dotted-version compare ("0.13.3" vs "0.9.9", "v" ok). */
internal fun compareVersionNames(a: String, b: String): Int {
    fun parts(v: String) = v.trim().removePrefix("v").split('.')
        .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    val pa = parts(a); val pb = parts(b)
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val d = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
        if (d != 0) return d
    }
    return 0
}

/** What a recorded installer attempt turned out to be. */
enum class InstallOutcome { NONE, SUCCEEDED, NOT_COMPLETED }

/**
 * Pure outcome decision, unit-tested: the system installer gives
 * no result back through ACTION_VIEW, so the attempt is recorded
 * before launching and judged when the user returns — still on a
 * version older than the target means the install did not
 * complete (refused, blocked, or cancelled; the UI says exactly
 * that, without guessing which), reaching the target or newer
 * (including skipping several releases at once) means success.
 */
internal fun installOutcome(
    pendingToVersion: String?,
    currentVersion: String,
): InstallOutcome {
    val target = pendingToVersion?.takeIf { it.isNotBlank() }
        ?: return InstallOutcome.NONE
    return if (compareVersionNames(currentVersion, target) >= 0) {
        InstallOutcome.SUCCEEDED
    } else {
        InstallOutcome.NOT_COMPLETED
    }
}

/** True for failures of the install step itself. */
internal fun isInstallFailure(failure: UpdateFailure?): Boolean =
    failure == UpdateFailure.INSTALL_NOT_COMPLETED ||
        failure == UpdateFailure.INSTALL_LAUNCH

/**
 * Pure decision, unit-tested: a transient check failure (dead
 * network while looking for updates) must never overwrite a
 * stored install failure. The install failure is the one the
 * user still has to act on, with its send-log button; erasing it
 * would also re-arm the installer's auto-launch over a refusal.
 */
internal fun failureOverwriteAllowed(
    existing: UpdateFailure?,
    newStage: String,
): Boolean = !(newStage == "check" && isInstallFailure(existing))

/**
 * Pure decision, unit-tested: a verified download auto-opens the
 * installer only at its intended moment (download completion /
 * first entry to the update page, decided by the caller), only
 * for the current ready version, and never again for a version
 * whose install already failed to launch or complete, while an
 * attempt is still pending, or when a newer version is already
 * known to supersede it. Returning to the foreground (share
 * sheet closed, background, rotation) is not such a moment.
 */
internal fun shouldAutoLaunchInstaller(
    readyVersion: String,
    pendingToVersion: String?,
    failure: UpdateFailure?,
    failureToVersion: String?,
    latestKnownVersion: String? = null,
): Boolean {
    if (pendingToVersion == readyVersion) return false
    if (latestKnownVersion != null &&
        compareVersionNames(latestKnownVersion, readyVersion) > 0
    ) {
        return false
    }
    return !(isInstallFailure(failure) &&
        failureToVersion == readyVersion)
}

/** What the "Download and install" button must do when tapped. */
internal enum class DownloadButtonAction {
    START_DOWNLOAD, LAUNCH_INSTALLER,
}

/**
 * Pure decision, unit-tested: with a verified download of the
 * very version the button offers already ready, tapping it opens
 * the installer for that download instead of starting a download
 * that would be kept as-is and silently hide the stored failure.
 */
internal fun downloadButtonAction(
    readyVersion: String?,
    offeredVersion: String,
): DownloadButtonAction =
    if (readyVersion == offeredVersion) {
        DownloadButtonAction.LAUNCH_INSTALLER
    } else {
        DownloadButtonAction.START_DOWNLOAD
    }

/** How long a stored check failure still reads as current. */
internal const val CHECK_FAILURE_DISPLAY_MS = 15L * 60 * 1000

/**
 * Pure decision, unit-tested: a stored failure is shown as a
 * current problem only while it is one. An install/download
 * failure stays until a new attempt or a real success clears
 * it; a transient check failure (no connection, server error)
 * is shown only while fresh and timestamped — an old one must
 * not greet the user forever with a send-log button for a
 * network hiccup that is long over.
 */
internal fun shouldDisplayStoredFailure(
    failure: UpdateFailure?,
    stage: String?,
    recordedAtMs: Long,
    nowMs: Long,
): Boolean {
    if (failure == null) return false
    if (stage != "check") return true
    if (recordedAtMs <= 0L) return false
    return nowMs - recordedAtMs <= CHECK_FAILURE_DISPLAY_MS
}

/**
 * Pure decision, unit-tested: a successful check clears a stored
 * failure only when it makes it obsolete — already on the latest
 * version, or a different (newer) update is now available. A
 * check that merely re-finds the version whose install failed
 * must not erase that failure.
 */
internal fun failureClearedByCheck(
    failureToVersion: String?,
    availableVersion: String?,
): Boolean = availableVersion == null ||
    availableVersion != failureToVersion

/** Parses a persisted failure code; unknown/absent means none. */
internal fun parseUpdateFailure(name: String?): UpdateFailure? =
    UpdateFailure.entries.firstOrNull { it.name == name }
