package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.ahmedgamalfawzyabdelaziz.agguard.log.AppLog

/**
 * Deepest-first Settings screens for installing a CA certificate.
 *
 * Android 14+ removed direct CA installation from apps, so the shortest
 * honest path is: save the .crt to Downloads, then land the user as
 * close as possible to "Install a certificate > CA certificate".
 *
 * v0.2.2 lesson (/ HyperOS): checking candidates with
 * resolveActivity is NOT enough — Android 11+ package visibility makes
 * resolveActivity return null for other apps' activities (including
 * Settings itself) unless the package/action is declared in <queries>,
 * so every candidate looked unresolvable and the user got a dead-end
 * toast even though Settings was perfectly launchable. The manifest now
 * declares the queries, and this chain additionally *tries* to launch
 * each candidate (catching ActivityNotFound/Security per attempt)
 * instead of trusting resolveActivity alone. The chain always ends
 * with ACTION_SETTINGS, which every Android device can resolve.
 * Every attempt is logged to AppLog so a future OEM failure is
 * diagnosable from the shared diagnostics report.
 */
object CaInstallSettings {

    /** (package, class) activity candidates, deepest first. */
    val ACTIVITY_CANDIDATES: List<Pair<String, String>> = listOf(
        // The "Install a certificate" type-picker screen itself
        // (CA certificate / VPN & app user certificate / Certificate),
        // where it exists as a Settings activity alias. Landing here
        // saves the user several taps; on devices without the alias
        // the chain falls through to Encryption & credentials etc.
        "com.android.settings" to
            "com.android.settings.Settings\$InstallCertificateSettingsActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$CertificateInstallSettingsActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$EncryptionAndCredentialSettingsActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$CredentialStorageActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$TrustedCredentialsSettingsActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$SecuritySettingsActivity",
        "com.android.settings" to
            "com.android.settings.Settings\$PrivacySettingsActivity",
    )

    /** Public actions, deepest first; ACTION_SETTINGS is the floor. */
    val ACTION_CANDIDATES: List<String> = listOf(
        Settings.ACTION_SECURITY_SETTINGS,
        Settings.ACTION_PRIVACY_SETTINGS,
        Settings.ACTION_SETTINGS,
    )

    /**
     * Try each candidate in order and launch the first that works.
     * Returns true if any Settings screen opened. The caller should
     * only toast when this returns false (ACTION_SETTINGS failing is
     * near-impossible on a real device).
     */
    fun open(context: Context): Boolean {
        // Deepest aliases first, but stop before the trusted-
        // credentials list: on HyperOS/Android 16 those aliases
        // resolve yet refuse to launch (ActivityNotFound, diag
        // 2026-12-18), so try the Encryption & credentials
        // fragment through the exported Settings activity next.
        // That screen holds "Install a certificate"; the trusted
        // list does not, so it is only a later fallback.
        for ((pkg, cls) in ACTIVITY_CANDIDATES.take(4)) {
            if (tryLaunch(context, Intent().setClassName(pkg, cls), cls)) return true
        }
        for (intent in fragmentIntents()) {
            if (tryLaunch(context, intent, "fragment:EncryptionAndCredential")) {
                return true
            }
        }
        for ((pkg, cls) in ACTIVITY_CANDIDATES.drop(4)) {
            if (tryLaunch(context, Intent().setClassName(pkg, cls), cls)) return true
        }
        for (action in ACTION_CANDIDATES) {
            if (tryLaunch(context, Intent(action), action)) return true
        }
        AppLog.log("CaInstall", "All settings intents failed, including ACTION_SETTINGS")
        return false
    }

    /**
     * Encryption & credentials via Settings' fragment mechanism
     * (":settings:show_fragment"), the standard AOSP route when
     * the per-screen activity aliases are not exported.
     */
    const val ENCRYPTION_FRAGMENT =
        "com.android.settings.EncryptionAndCredential"

    fun fragmentIntents(): List<Intent> {
        val fragment = ENCRYPTION_FRAGMENT
        return listOf(
            Intent(Settings.ACTION_SECURITY_SETTINGS)
                .putExtra(":settings:show_fragment", fragment),
            Intent().setClassName("com.android.settings", "com.android.settings.SubSettings")
                .putExtra(":settings:show_fragment", fragment),
            Intent().setClassName("com.android.settings", "com.android.settings.Settings")
                .putExtra(":settings:show_fragment", fragment),
        )
    }

    private fun tryLaunch(context: Context, intent: Intent, label: String): Boolean {
        val component = intent.resolveActivity(context.packageManager)
        val info = component?.let {
            runCatching {
                context.packageManager.getActivityInfo(it, 0)
            }.getOrNull()
        }
        val detail = if (component == null) {
            "resolved=false"
        } else {
            "resolved=true exported=${info?.exported} enabled=${info?.enabled}"
        }
        return try {
            context.startActivity(intent)
            AppLog.log("CaInstall", "Opened settings via $label ($detail)")
            true
        } catch (e: ActivityNotFoundException) {
            // Resolved-but-not-launchable is the HyperOS alias case:
            // log exported/enabled so the next diag names the cause.
            AppLog.log(
                "CaInstall",
                "Settings intent $label not launchable ($detail): ${e.message}",
            )
            false
        } catch (e: SecurityException) {
            AppLog.log("CaInstall", "Settings intent $label blocked: ${e.message}")
            false
        }
    }
}
