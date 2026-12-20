package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings

/** One launchable app the user can exclude from filtering. */
data class BypassApp(
    val packageName: String,
    val label: String,
)

/**
 * Phase 4 split tunneling: per-app exclusion from the VPN tunnel via
 * VpnService.Builder.addDisallowedApplication. An excluded app's traffic
 * never enters the TUN at all — no DNS/SNI blocking and no HTTPS
 * inspection. That is the escape hatch for rewarded ads (the game must
 * load the ad to grant the reward), bank/pinning apps, and anything
 * filtering breaks. One toggle, fully excluded; there is deliberately
 * no separate inspection-only exclusion to keep the model simple.
 *
 * Package visibility: the picker lists launchable apps through a
 * MAIN/LAUNCHER query (declared in the manifest <queries>), which is
 * exactly the user-facing set (games, banks, browsers) and needs no
 * QUERY_ALL_PACKAGES permission. The broad permission would also raise
 * Play-policy questions; the narrow query avoids both.
 */
object AppBypass {

    private const val KEY_EXCLUDED_PACKAGES = "excluded_packages"

    /**
     * Core service packages with no launcher entry. They are declared
     * in the manifest <queries> so they can be listed/excluded without
     * QUERY_ALL_PACKAGES; absent ones are skipped.
     */
    val SERVICE_PACKAGES = listOf(
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
        "com.google.android.youtube",
        "com.google.android.apps.photos",
        "com.google.android.gm",
        "com.google.android.apps.docs",
        "com.google.android.apps.maps",
        "com.google.android.calendar",
        "com.google.android.contacts",
        "com.google.android.apps.tachyon",
    )

    /** Pure: drop selections that are no longer installed (or are us). */
    fun prune(
        selected: Set<String>,
        installed: Set<String>,
        ownPackage: String,
    ): Set<String> = selected.filterTo(mutableSetOf()) {
        it in installed && it != ownPackage
    }

    /** Pure: toggle one package in the selection. */
    fun toggled(selected: Set<String>, packageName: String, excluded: Boolean): Set<String> =
        if (excluded) selected + packageName else selected - packageName

    /** Pure: case-insensitive match on label or package for the search box. */
    fun matches(app: BypassApp, query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        return app.label.lowercase().contains(q) ||
            app.packageName.lowercase().contains(q)
    }

    fun loadExcluded(context: Context): Set<String> =
        context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_EXCLUDED_PACKAGES, emptySet())
            ?.toSet() ?: emptySet()

    fun saveExcluded(context: Context, excluded: Set<String>) {
        context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_EXCLUDED_PACKAGES, excluded.toSet())
            .apply()
    }

    /**
     * Excluded packages that are still installed; stale entries (app
     * uninstalled since selection) are pruned from storage so the VPN
     * builder never sees them.
     */
    fun excludedInstalled(context: Context): Set<String> {
        val selected = loadExcluded(context)
        if (selected.isEmpty()) return emptySet()
        val pm = context.packageManager
        val installed = selected.filterTo(mutableSetOf()) { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        val pruned = prune(selected, installed, context.packageName)
        if (pruned != selected) saveExcluded(context, pruned)
        return pruned
    }

    /**
     * Launchable apps (MAIN/LAUNCHER), de-duplicated by package, our own
     * package removed, sorted excluded-first then by label so the user's
     * current choices stay visible at the top.
     */
    fun launchableApps(context: Context, excluded: Set<String>): List<BypassApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = LinkedHashMap<String, BypassApp>()
        for (info in pm.queryIntentActivities(intent, 0)) {
            val pkg = info.activityInfo.packageName
            if (pkg == context.packageName || pkg in apps) continue
            val label = info.loadLabel(pm).toString().ifBlank { pkg }
            apps[pkg] = BypassApp(pkg, label)
        }
        for (pkg in SERVICE_PACKAGES) {
            if (pkg == context.packageName || pkg in apps) continue
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                apps[pkg] = BypassApp(
                    pkg,
                    pm.getApplicationLabel(info).toString().ifBlank { pkg },
                )
            }
        }
        return apps.values.sortedWith(
            compareByDescending<BypassApp> { it.packageName in excluded }
                .thenBy { it.label.lowercase() },
        )
    }
}
