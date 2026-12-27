package io.github.ahmedgamalfawzyabdelaziz.agguard.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallStateTest {

    @Test
    fun `installer refusal leaves old version and is detected`() {
        // Downloaded+verified, installer refused/blocked/cancelled:
        // still on the old version when the user returns.
        assertEquals(
            InstallOutcome.NOT_COMPLETED,
            installOutcome("0.13.3", "0.13.2"),
        )
        // Skipping several releases at once, same detection.
        assertEquals(
            InstallOutcome.NOT_COMPLETED,
            installOutcome("0.13.3", "0.12.0"),
        )
    }

    @Test
    fun `reaching target or newer is success and clears failure`() {
        assertEquals(
            InstallOutcome.SUCCEEDED,
            installOutcome("0.13.3", "0.13.3"),
        )
        // Installed something even newer meanwhile (manual install).
        assertEquals(
            InstallOutcome.SUCCEEDED,
            installOutcome("0.13.3", "0.14.0"),
        )
        // No recorded attempt: nothing to judge.
        assertEquals(InstallOutcome.NONE, installOutcome(null, "0.13.2"))
        assertEquals(InstallOutcome.NONE, installOutcome("", "0.13.2"))
    }

    @Test
    fun `returning to page shows failure instead of relaunching`() {
        // Recorded install failure for this version: no auto-launch.
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null,
                UpdateFailure.INSTALL_NOT_COMPLETED, "0.13.3",
            ),
        )
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null,
                UpdateFailure.INSTALL_LAUNCH, "0.13.3",
            ),
        )
        // Attempt still pending resolution: no auto-launch either.
        assertFalse(
            shouldAutoLaunchInstaller("0.13.3", "0.13.3", null, null),
        )
        // Fresh verified download, no failure: auto-launch as before.
        assertTrue(
            shouldAutoLaunchInstaller("0.13.3", null, null, null),
        )
        // Failure was for an older target; a newer download is a
        // new attempt and may auto-launch.
        assertTrue(
            shouldAutoLaunchInstaller(
                "0.13.4", null,
                UpdateFailure.INSTALL_NOT_COMPLETED, "0.13.3",
            ),
        )
        // A check/download failure does not block installing a
        // verified download.
        assertTrue(
            shouldAutoLaunchInstaller(
                "0.13.3", null, UpdateFailure.NETWORK, "0.13.3",
            ),
        )
    }

    @Test
    fun `check clears failure only when it makes it obsolete`() {
        // Already latest: failure is over.
        assertTrue(failureClearedByCheck("0.13.3", null))
        // A different update is available now.
        assertTrue(failureClearedByCheck("0.13.3", "0.13.4"))
        // Re-finding the failed version keeps the failure visible.
        assertFalse(failureClearedByCheck("0.13.3", "0.13.3"))
    }

    @Test
    fun `persisted failure codes parse back, unknown means none`() {
        assertEquals(
            UpdateFailure.INSTALL_NOT_COMPLETED,
            parseUpdateFailure("INSTALL_NOT_COMPLETED"),
        )
        assertNull(parseUpdateFailure(null))
        assertNull(parseUpdateFailure("NOPE"))
    }

    @Test
    fun `check failure never overwrites install failure`() {
        // Refusal stored, then a network check failure: the
        // install failure (and its send-log button) survives, so
        // entering the update page shows it and does not
        // auto-launch the installer over the refusal.
        assertFalse(
            failureOverwriteAllowed(
                UpdateFailure.INSTALL_NOT_COMPLETED, "check",
            ),
        )
        assertFalse(
            failureOverwriteAllowed(
                UpdateFailure.INSTALL_LAUNCH, "check",
            ),
        )
        // Other combinations still record normally.
        assertTrue(failureOverwriteAllowed(null, "check"))
        assertTrue(
            failureOverwriteAllowed(UpdateFailure.NETWORK, "check"),
        )
        assertTrue(
            failureOverwriteAllowed(
                UpdateFailure.INSTALL_NOT_COMPLETED, "install",
            ),
        )
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null,
                UpdateFailure.INSTALL_NOT_COMPLETED, "0.13.3",
                latestKnownVersion = "0.13.3",
            ),
        )
    }

    @Test
    fun `auto-launch only for current ready version`() {
        // Refused 0.13.3, a check then finds 0.13.4, user leaves
        // and returns: the superseded ready download must not
        // auto-open, with or without the recorded failure.
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null,
                UpdateFailure.INSTALL_NOT_COMPLETED, "0.13.3",
                latestKnownVersion = "0.13.4",
            ),
        )
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null, null, null,
                latestKnownVersion = "0.13.4",
            ),
        )
        // Ready is the latest known: intended-moment launch.
        assertTrue(
            shouldAutoLaunchInstaller(
                "0.13.4", null, null, null,
                latestKnownVersion = "0.13.4",
            ),
        )
        assertTrue(
            shouldAutoLaunchInstaller(
                "0.13.4", null, null, null,
                latestKnownVersion = null,
            ),
        )
    }

    @Test
    fun `download button launches installer when same version ready`() {
        // Refusal, then tapping "Download and install" for the
        // already-ready version opens the installer instead of
        // doing nothing and hiding the failure.
        assertEquals(
            DownloadButtonAction.LAUNCH_INSTALLER,
            downloadButtonAction("0.13.3", "0.13.3"),
        )
        assertEquals(
            DownloadButtonAction.START_DOWNLOAD,
            downloadButtonAction(null, "0.13.3"),
        )
        assertEquals(
            DownloadButtonAction.START_DOWNLOAD,
            downloadButtonAction("0.13.3", "0.13.4"),
        )
    }

    @Test
    fun `old transient check failure is not a current problem`() {
        val now = 1_000_000_000L
        // Fresh check failure: shown.
        assertTrue(
            shouldDisplayStoredFailure(
                UpdateFailure.NETWORK, "check", now - 60_000, now,
            ),
        )
        // Old check failure: not shown as current, no send-log
        // button greeting the user forever.
        assertFalse(
            shouldDisplayStoredFailure(
                UpdateFailure.NETWORK, "check",
                now - CHECK_FAILURE_DISPLAY_MS - 1, now,
            ),
        )
        // No timestamp/context: not shown.
        assertFalse(
            shouldDisplayStoredFailure(
                UpdateFailure.NETWORK, "check", 0L, now,
            ),
        )
        // Install/download failures stay until cleared, however
        // old: process death during the installer restores the
        // failure and its manual-install step.
        assertTrue(
            shouldDisplayStoredFailure(
                UpdateFailure.INSTALL_NOT_COMPLETED, "install",
                now - 7L * 24 * 3600 * 1000, now,
            ),
        )
        assertTrue(
            shouldDisplayStoredFailure(
                UpdateFailure.CHECKSUM, "download", 0L, now,
            ),
        )
        assertFalse(
            shouldDisplayStoredFailure(null, "check", now, now),
        )
    }

    @Test
    fun `refusal then network failure then entering update page`() {
        // Full sequence: installer refuses 0.13.3 (stored), a
        // later check fails on the network, then the user enters
        // the update page. The stored failure is still the
        // refusal, it is displayed with its send-log button, and
        // the installer is not auto-launched over it.
        var stored: UpdateFailure? =
            UpdateFailure.INSTALL_NOT_COMPLETED
        if (failureOverwriteAllowed(stored, "check")) {
            stored = UpdateFailure.NETWORK
        }
        assertEquals(UpdateFailure.INSTALL_NOT_COMPLETED, stored)
        assertTrue(
            shouldDisplayStoredFailure(
                stored, "install", 1_000L, 1_000_000_000L,
            ),
        )
        assertFalse(
            shouldAutoLaunchInstaller(
                "0.13.3", null, stored, "0.13.3",
                latestKnownVersion = "0.13.3",
            ),
        )
        // Tapping "Download and install" now opens the installer
        // for the ready download instead of hiding the failure.
        assertEquals(
            DownloadButtonAction.LAUNCH_INSTALLER,
            downloadButtonAction("0.13.3", "0.13.3"),
        )
    }
}
