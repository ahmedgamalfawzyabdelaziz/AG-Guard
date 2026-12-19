package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** UI language. Arabic is the default, regardless of the system locale. */
enum class AppLanguage(val tag: String) {
    ARABIC("ar"),
    ENGLISH("en"),
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    AMOLED,
}

data class UiSettings(
    val language: AppLanguage = AppLanguage.ARABIC,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val startOnBoot: Boolean = true,
    val blockQuic: Boolean = true,
    val blockPopups: Boolean = true,
    val autoUpdateCheck: Boolean = true,
)

/**
 * Tiny SharedPreferences-backed store for UI preferences. Deliberately no
 * DataStore/AppCompat dependency: three values, read once at startup and on
 * change, applied by recreating the activity (language) or recomposing
 * (theme). Nothing here runs in the background.
 */
class AppSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): UiSettings = UiSettings(
        language = runCatching {
            AppLanguage.valueOf(prefs.getString(KEY_LANGUAGE, null) ?: "")
        }.getOrDefault(AppLanguage.ARABIC),
        themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "")
        }.getOrDefault(ThemeMode.SYSTEM),
        dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, true),
        startOnBoot = prefs.getBoolean(KEY_START_ON_BOOT, true),
        blockQuic = prefs.getBoolean(KEY_BLOCK_QUIC, true),
        blockPopups = prefs.getBoolean(KEY_BLOCK_POPUPS, true),
        autoUpdateCheck = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, true),
    )

    fun save(settings: UiSettings) {
        prefs.edit()
            .putString(KEY_LANGUAGE, settings.language.name)
            .putString(KEY_THEME, settings.themeMode.name)
            .putBoolean(KEY_DYNAMIC_COLOR, settings.dynamicColor)
            .putBoolean(KEY_START_ON_BOOT, settings.startOnBoot)
            .putBoolean(KEY_BLOCK_QUIC, settings.blockQuic)
            .putBoolean(KEY_BLOCK_POPUPS, settings.blockPopups)
            .putBoolean(KEY_AUTO_UPDATE_CHECK, settings.autoUpdateCheck)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "agguard_ui"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_BLOCK_QUIC = "block_quic"
        private const val KEY_BLOCK_POPUPS = "block_popups"
        private const val KEY_AUTO_UPDATE_CHECK = "auto_update_check"
        private const val KEY_FILTERING_WAS_ON = "filtering_was_on"

        fun isStartOnBootEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_START_ON_BOOT, true)

        fun isBlockQuicEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_BLOCK_QUIC, true)

        fun isAutoUpdateCheckEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_UPDATE_CHECK, true)

        fun isBlockPopupsEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_BLOCK_POPUPS, true)

        fun wasFilteringOn(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_FILTERING_WAS_ON, false)

        /** Persisted across reboot; manual stop clears it (no auto-start loop). */
        fun setFilteringWasOn(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_FILTERING_WAS_ON, on).commit() // survive process kill during app update
        }

        /**
         * Wraps [base] with the persisted app language so string resources
         * and layout direction (RTL for Arabic, LTR for English) follow the
         * in-app choice instead of the system locale. Called from
         * attachBaseContext of the activity (and the VPN service, so its
         * notification matches). Reading prefs here is one small file read
         * at process/component start; no polling.
         */
        fun wrapWithLocale(base: Context): Context {
            val prefs = base.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val language = runCatching {
                AppLanguage.valueOf(prefs.getString(KEY_LANGUAGE, null) ?: "")
            }.getOrDefault(AppLanguage.ARABIC)
            val locale = Locale(language.tag)
            val config = Configuration(base.resources.configuration)
            config.setLocale(locale)
            config.setLayoutDirection(locale)
            return base.createConfigurationContext(config)
        }
    }
}
