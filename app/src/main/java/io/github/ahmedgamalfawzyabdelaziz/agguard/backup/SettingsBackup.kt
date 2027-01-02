package io.github.ahmedgamalfawzyabdelaziz.agguard.backup

import android.content.Context
import io.github.ahmedgamalfawzyabdelaziz.agguard.ca.CaManager
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.Blocklist
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterListId
import io.github.ahmedgamalfawzyabdelaziz.agguard.filter.FilterLists
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppFontSize
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppLanguage
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.ThemeMode
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.UiSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.AppBypass
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.FilterSchedule
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.ScheduleConfig

/**
 * Settings backup/restore as a single JSON file the user exports and
 * imports through the system file picker (SAF). No storage permission,
 * no account, no network.
 *
 * What is included: UI preferences, the filtering schedule, the HTTPS
 * inspection toggle, filter-list toggles, the user allowlist, and
 * per-app exclusions.
 *
 * What is NEVER included: the CA certificate or its private key (the
 * key never leaves the device; on a new phone the user generates and
 * installs a fresh local CA), downloaded filter-list files (they
 * re-download from their official sources), counters/statistics, and
 * logs. Unknown fields in an imported file are ignored, so a file
 * carrying e.g. a "ca" object restores nothing from it.
 *
 * Import is all-or-nothing: the whole file is parsed and validated
 * (schema, types, enum values, ranges, domain/package shapes, size
 * caps) before anything is applied. A malformed file changes nothing.
 *
 * JSON is hand-rolled for this fixed schema (no new dependency; the
 * platform org.json is unavailable to JVM unit tests). The parser is
 * strict: trailing content, excessive nesting, and bad escapes fail.
 */
data class SettingsBackupData(
    val ui: UiSettings,
    val schedule: ScheduleConfig,
    val inspectionEnabled: Boolean,
    /** FilterListId.key -> enabled. The adult extra source follows the
     *  family toggle and is not stored separately. */
    val filterEnabled: Map<String, Boolean>,
    val allowlist: List<String>,
    val excludedPackages: List<String>,
    /** False for a backup written before the font-size setting
     *  existed: importing it keeps the current font size instead of
     *  silently resetting it to the default. */
    val hasFontSize: Boolean = true,
)

object SettingsBackup {

    const val SCHEMA = 1
    const val MAX_BYTES = 1_000_000
    private const val MAX_ALLOWLIST = 5_000
    private const val MAX_EXCLUDED = 1_000
    private val PACKAGE_REGEX =
        Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    // ------------------------------------------------------------ collect

    fun collect(context: Context): SettingsBackupData = SettingsBackupData(
        ui = AppSettings(context).load(),
        schedule = FilterSchedule.load(context),
        // The effective state the switch shows, never the raw
        // preference: a stale true with no certificate behind it
        // exports as off, exactly as displayed.
        inspectionEnabled = CaManager(context).status().inspectionEnabled,
        filterEnabled = FilterLists.status(context)
            .filter { it.id != FilterListId.STEVENBLACK_ADULT }
            .associate { it.id.key to it.enabled },
        allowlist = FilterLists.userAllowlist(context),
        excludedPackages = AppBypass.loadExcluded(context).sorted(),
    )

    /** Applies a validated backup. Call off the main thread. */
    fun apply(context: Context, data: SettingsBackupData) {
        val settings = AppSettings(context)
        val ui = if (data.hasFontSize) {
            data.ui
        } else {
            data.ui.copy(fontSize = settings.load().fontSize)
        }
        settings.save(ui)
        CaManager(context).inspectionEnabled = data.inspectionEnabled
        FilterLists.applyBackup(context, data.filterEnabled, data.allowlist)
        AppBypass.saveExcluded(context, data.excludedPackages.toSet())
        // Last: saving the schedule applies it (may start/stop filtering).
        FilterSchedule.save(context, data.schedule)
    }

    // -------------------------------------------------------------- encode

    fun encode(data: SettingsBackupData): String {
        val out = StringBuilder()
        out.append("{\n")
        out.append("  \"app\": \"AG-Guard\",\n")
        out.append("  \"schema\": $SCHEMA,\n")
        out.append("  \"ui\": {")
        out.append("\"language\": ${quote(data.ui.language.name)}, ")
        out.append("\"themeMode\": ${quote(data.ui.themeMode.name)}, ")
        out.append("\"dynamicColor\": ${data.ui.dynamicColor}, ")
        out.append("\"startOnBoot\": ${data.ui.startOnBoot}, ")
        out.append("\"blockQuic\": ${data.ui.blockQuic}, ")
        out.append("\"blockPopups\": ${data.ui.blockPopups}, ")
        out.append("\"autoUpdateCheck\": ${data.ui.autoUpdateCheck}, ")
        out.append("\"fontSize\": ${quote(data.ui.fontSize.name)}},\n")
        out.append("  \"schedule\": {")
        out.append("\"enabled\": ${data.schedule.enabled}, ")
        out.append("\"startMinute\": ${data.schedule.startMinute}, ")
        out.append("\"endMinute\": ${data.schedule.endMinute}, ")
        out.append("\"daysMask\": ${data.schedule.daysMask}},\n")
        out.append("  \"inspectionEnabled\": ${data.inspectionEnabled},\n")
        out.append("  \"filters\": {")
        out.append(
            data.filterEnabled.entries.sortedBy { it.key }
                .joinToString(", ") { "${quote(it.key)}: ${it.value}" },
        )
        out.append("},\n")
        out.append("  \"allowlist\": [")
        out.append(data.allowlist.joinToString(", ") { quote(it) })
        out.append("],\n")
        out.append("  \"excludedPackages\": [")
        out.append(data.excludedPackages.joinToString(", ") { quote(it) })
        out.append("]\n}\n")
        return out.toString()
    }

    private fun quote(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c.code < 0x20) {
                    out.append("\\u%04x".format(c.code))
                } else {
                    out.append(c)
                }
            }
        }
        return out.append('"').toString()
    }

    // -------------------------------------------------------------- decode

    /** Returns null for anything malformed or out of range. */
    fun decode(json: String): SettingsBackupData? {
        if (json.length > MAX_BYTES) return null
        val root = JsonParser(json).parse() as? Map<*, *> ?: return null
        if (root["app"] != "AG-Guard") return null
        if ((root["schema"] as? Number)?.toInt() != SCHEMA) return null

        val uiMap = root["ui"] as? Map<*, *> ?: return null
        val language = enumValue<AppLanguage>(uiMap["language"]) ?: return null
        val theme = enumValue<ThemeMode>(uiMap["themeMode"]) ?: return null
        // Optional for old backups; present-but-invalid still fails
        // the whole import (strict schema).
        val fontSizeRaw = uiMap["fontSize"]
        val fontSize = if (fontSizeRaw == null) {
            null
        } else {
            enumValue<AppFontSize>(fontSizeRaw) ?: return null
        }
        val ui = UiSettings(
            language = language,
            themeMode = theme,
            fontSize = fontSize ?: AppFontSize.DEFAULT,
            dynamicColor = uiMap.bool("dynamicColor") ?: return null,
            startOnBoot = uiMap.bool("startOnBoot") ?: return null,
            blockQuic = uiMap.bool("blockQuic") ?: return null,
            blockPopups = uiMap.bool("blockPopups") ?: return null,
            autoUpdateCheck = uiMap.bool("autoUpdateCheck") ?: return null,
        )

        val scheduleMap = root["schedule"] as? Map<*, *> ?: return null
        val schedule = ScheduleConfig(
            enabled = scheduleMap.bool("enabled") ?: return null,
            startMinute = scheduleMap.int("startMinute") ?: return null,
            endMinute = scheduleMap.int("endMinute") ?: return null,
            daysMask = scheduleMap.int("daysMask") ?: return null,
        )
        if (!schedule.isValid()) return null

        val inspection = root.bool("inspectionEnabled") ?: return null

        val filtersMap = root["filters"] as? Map<*, *> ?: return null
        val knownKeys = FilterListId.entries
            .filter { it != FilterListId.STEVENBLACK_ADULT }
            .map { it.key }.toSet()
        val filters = LinkedHashMap<String, Boolean>()
        for ((key, value) in filtersMap) {
            if (key !is String || key !in knownKeys || value !is Boolean) {
                return null
            }
            filters[key] = value
        }

        val allowlistRaw = root["allowlist"] as? List<*> ?: return null
        if (allowlistRaw.size > MAX_ALLOWLIST) return null
        val allowlist = LinkedHashSet<String>()
        for (entry in allowlistRaw) {
            val domain = (entry as? String)?.let { Blocklist.normalize(it) }
                ?: return null
            allowlist += domain
        }

        val excludedRaw = root["excludedPackages"] as? List<*> ?: return null
        if (excludedRaw.size > MAX_EXCLUDED) return null
        val excluded = LinkedHashSet<String>()
        for (entry in excludedRaw) {
            val pkg = entry as? String ?: return null
            if (pkg.length > 255 || !PACKAGE_REGEX.matches(pkg)) return null
            excluded += pkg
        }

        return SettingsBackupData(
            ui = ui,
            schedule = schedule,
            inspectionEnabled = inspection,
            filterEnabled = filters,
            allowlist = allowlist.sorted(),
            excludedPackages = excluded.sorted(),
            hasFontSize = fontSize != null,
        )
    }

    private inline fun <reified T : Enum<T>> enumValue(value: Any?): T? =
        (value as? String)?.let { name ->
            enumValues<T>().firstOrNull { it.name == name }
        }

    private fun Map<*, *>.bool(key: String): Boolean? = this[key] as? Boolean

    private fun Map<*, *>.int(key: String): Int? {
        val number = this[key] as? Number ?: return null
        val asDouble = number.toDouble()
        if (asDouble % 1.0 != 0.0) return null
        return number.toInt()
    }
}

/** Minimal strict JSON parser: objects, arrays, strings, numbers,
 *  booleans, null. Depth-capped; trailing content is an error. */
private class JsonParser(private val text: String) {
    private var pos = 0

    fun parse(): Any? {
        val value = value(depth = 0) ?: return null
        skipWhitespace()
        return if (pos == text.length) value else null
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\n\r") pos++
    }

    private fun value(depth: Int): Any? {
        if (depth > 10) return null
        skipWhitespace()
        if (pos >= text.length) return null
        return when (text[pos]) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> number()
        }
    }

    private fun literal(word: String, result: Any?): Any? {
        if (!text.startsWith(word, pos)) return null
        pos += word.length
        // "null" parses to null, which callers treat as failure; that is
        // fine because no valid backup field is null.
        return result ?: FAIL
    }

    private fun obj(depth: Int): Map<String, Any?>? {
        pos++ // {
        val map = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (pos < text.length && text[pos] == '}') {
            pos++
            return map
        }
        while (true) {
            skipWhitespace()
            val key = string() ?: return null
            skipWhitespace()
            if (pos >= text.length || text[pos] != ':') return null
            pos++
            val value = value(depth + 1) ?: return null
            if (value === FAIL) return null
            map[key] = value
            skipWhitespace()
            if (pos >= text.length) return null
            when (text[pos]) {
                ',' -> pos++
                '}' -> {
                    pos++
                    return map
                }
                else -> return null
            }
        }
    }

    private fun arr(depth: Int): List<Any?>? {
        pos++ // [
        val list = ArrayList<Any?>()
        skipWhitespace()
        if (pos < text.length && text[pos] == ']') {
            pos++
            return list
        }
        while (true) {
            val value = value(depth + 1) ?: return null
            if (value === FAIL) return null
            list += value
            skipWhitespace()
            if (pos >= text.length) return null
            when (text[pos]) {
                ',' -> pos++
                ']' -> {
                    pos++
                    return list
                }
                else -> return null
            }
        }
    }

    private fun string(): String? {
        if (pos >= text.length || text[pos] != '"') return null
        pos++
        val out = StringBuilder()
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '"' -> return out.toString()
                '\\' -> {
                    if (pos >= text.length) return null
                    when (val esc = text[pos++]) {
                        '"', '\\', '/' -> out.append(esc)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (pos + 4 > text.length) return null
                            val hex = text.substring(pos, pos + 4)
                            val code = hex.toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            pos += 4
                        }
                        else -> return null
                    }
                }
                else -> {
                    if (c.code < 0x20) return null
                    out.append(c)
                }
            }
        }
        return null
    }

    private fun number(): Number? {
        val start = pos
        if (pos < text.length && text[pos] == '-') pos++
        var digits = 0
        while (pos < text.length && text[pos].isDigit()) {
            pos++
            digits++
        }
        if (digits == 0) return null
        var isDouble = false
        if (pos < text.length && text[pos] == '.') {
            isDouble = true
            pos++
            var fraction = 0
            while (pos < text.length && text[pos].isDigit()) {
                pos++
                fraction++
            }
            if (fraction == 0) return null
        }
        if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
            isDouble = true
            pos++
            if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
            var exponent = 0
            while (pos < text.length && text[pos].isDigit()) {
                pos++
                exponent++
            }
            if (exponent == 0) return null
        }
        val raw = text.substring(start, pos)
        return if (isDouble) raw.toDoubleOrNull() else raw.toLongOrNull()
    }

    private companion object {
        val FAIL = Any()
    }
}
