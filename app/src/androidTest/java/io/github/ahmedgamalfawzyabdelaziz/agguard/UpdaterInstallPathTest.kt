package io.github.ahmedgamalfawzyabdelaziz.agguard

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.AppUpdater
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateChecker
import io.github.ahmedgamalfawzyabdelaziz.agguard.update.UpdateFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Updater install-path gate, runnable on the oldest supported
 * Android (API 26) as well as current: signer-set extraction must
 * not crash on API 26/27 (no SigningInfo there), the installer
 * intent must resolve, the unknown-sources intent must be
 * well-formed, a recorded update failure must appear in the
 * shareable diagnostics without leaking, and — when CI passes
 * `upgradeFirstInstallTime` — this build must have installed over
 * the older release keeping its data directory (same
 * firstInstallTime) and signer.
 */
@RunWith(AndroidJUnit4::class)
class UpdaterInstallPathTest {

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun signerSetAndInstallIntentsWorkOnThisAndroid() {
        val signers = AppUpdater.signerSha256Set(context, null)
        assertTrue("installed signer set must be readable", signers.isNotEmpty())
        assertTrue(signers.all { it.matches(Regex("[0-9a-f]{64}")) })
        // Archive parsing is the actual verification path for a
        // downloaded APK; on API 26/27 it must use the legacy
        // signatures array and agree with the installed set.
        val archiveSigners = AppUpdater.signerSha256Set(
            context, File(context.applicationInfo.sourceDir),
        )
        assertEquals(
            "archive signer set must equal installed signer set",
            signers, archiveSigners,
        )

        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "probe.apk").apply { writeBytes(byteArrayOf(0)) }
        val install = AppUpdater.installIntent(context, apk)
        assertEquals(Intent.ACTION_VIEW, install.action)
        assertEquals(
            "application/vnd.android.package-archive", install.type,
        )
        assertNotNull("installer intent carries a FileProvider uri", install.data)
        assertTrue(
            install.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
        )
        // A resolver exists on every supported Android (the system
        // package installer); launching it is the user's tap.
        assertNotNull(
            context.packageManager.resolveActivity(install, 0),
        )

        val unknown = AppUpdater.unknownSourcesIntent(context)
        assertEquals(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            unknown.action,
        )
        // canInstall must answer, not crash, on old Android too.
        AppUpdater.canInstall(context)
    }

    @Test
    fun recordedUpdateFailureAppearsInDiagnosticsSafely() {
        UpdateChecker.recordFailure(
            context, "install", UpdateFailure.INSTALL_LAUNCH,
            toVersion = "9.9.9", variant = "arm64-v8a",
        )
        val report = AppLog.buildReport(context)
        assertTrue(report.contains("last update failure: stage=install"))
        assertTrue(report.contains("reason=INSTALL_LAUNCH"))
        assertTrue(report.contains("to=9.9.9"))
        assertFalse(report.contains("http://"))
        assertFalse(report.contains("https://"))
    }

    @Test
    fun upgradeKeptDataDirectoryAndSigner() {
        val args = InstrumentationRegistry.getArguments()
        val expectedFirst = args.getString("upgradeFirstInstallTime")
            ?.toLongOrNull() ?: return // not an upgrade run
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (expectedFirst > 1) {
            // Exact (to the second; dumpsys truncates to seconds):
            // install-over kept the original data directory.
            assertEquals(
                "install-over must keep the original data directory",
                expectedFirst / 1000, info.firstInstallTime / 1000,
            )
        } else {
            assertTrue(
                "install-over must keep the original data directory " +
                    "(first=${info.firstInstallTime} last=${info.lastUpdateTime})",
                info.lastUpdateTime - info.firstInstallTime > 60_000,
            )
        }
        args.getString("expectedVersion")?.let {
            assertEquals(it, info.versionName)
        }
        assertTrue(AppUpdater.signerSha256Set(context, null).isNotEmpty())
    }
}
