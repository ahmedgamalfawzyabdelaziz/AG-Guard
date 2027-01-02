package io.github.ahmedgamalfawzyabdelaziz.agguard.backup

import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppFontSize
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.AppLanguage
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.ThemeMode
import io.github.ahmedgamalfawzyabdelaziz.agguard.ui.UiSettings
import io.github.ahmedgamalfawzyabdelaziz.agguard.vpn.ScheduleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupTest {

    private val sample = SettingsBackupData(
        ui = UiSettings(
            language = AppLanguage.ENGLISH,
            themeMode = ThemeMode.AMOLED,
            dynamicColor = false,
            startOnBoot = false,
            blockQuic = false,
            blockPopups = true,
            autoUpdateCheck = false,
        ),
        schedule = ScheduleConfig(
            enabled = true, startMinute = 22 * 60, endMinute = 6 * 60,
            daysMask = 0b0011111,
        ),
        inspectionEnabled = false,
        filterEnabled = mapOf(
            "adguard_dns" to true,
            "hagezi_nsfw" to true,
            "stevenblack" to false,
        ),
        allowlist = listOf("example.com", "sub.example.org"),
        excludedPackages = listOf("com.example.app"),
    )

    @Test
    fun roundTripPreservesEverything() {
        val decoded = SettingsBackup.decode(SettingsBackup.encode(sample))
        assertEquals(sample, decoded)
    }

    @Test
    fun fontSizeRoundTrips() {
        val bigger = sample.copy(
            ui = sample.ui.copy(fontSize = AppFontSize.LARGER),
        )
        assertEquals(bigger, SettingsBackup.decode(SettingsBackup.encode(bigger)))
    }

    @Test
    fun oldBackupWithoutFontSizeKeepsCurrent() {
        // A backup written before the font-size setting has no field:
        // it must decode, flag the absence (apply keeps the current
        // size), and never silently reset to default.
        val json = SettingsBackup.encode(sample)
            .replace(", \"fontSize\": \"DEFAULT\"", "")
        val decoded = SettingsBackup.decode(json)
        assertTrue(decoded != null)
        assertFalse(decoded!!.hasFontSize)
    }

    @Test
    fun invalidFontSizeRejectsWholeImport() {
        val json = SettingsBackup.encode(sample)
            .replace("\"fontSize\": \"DEFAULT\"", "\"fontSize\": \"HUGE\"")
        assertNull(SettingsBackup.decode(json))
    }

    @Test
    fun exportNeverContainsSecrets() {
        val json = SettingsBackup.encode(sample)
        for (forbidden in listOf(
            "private", "key", "certificate", "ca-", "password", "token",
        )) {
            assertFalse(
                "export must not mention $forbidden",
                json.lowercase().contains(forbidden),
            )
        }
    }

    @Test
    fun unknownFieldsIgnoredIncludingFakeCa() {
        val json = SettingsBackup.encode(sample).replace(
            "\"app\": \"AG-Guard\",",
            "\"app\": \"AG-Guard\", \"ca\": {\"privateKey\": \"AAAA\"},",
        )
        // Parses fine, but the ca object restores nothing.
        assertEquals(sample, SettingsBackup.decode(json))
    }

    @Test
    fun rejectsWrongAppAndSchema() {
        val json = SettingsBackup.encode(sample)
        assertNull(SettingsBackup.decode(json.replace("AG-Guard", "Other")))
        assertNull(
            SettingsBackup.decode(json.replace("\"schema\": 1", "\"schema\": 2")),
        )
        assertNull(SettingsBackup.decode("{}"))
        assertNull(SettingsBackup.decode("not json"))
        assertNull(SettingsBackup.decode(json + "trailing"))
        assertNull(SettingsBackup.decode(json.dropLast(3)))
    }

    @Test
    fun rejectsBadTypesAndEnums() {
        val json = SettingsBackup.encode(sample)
        assertNull(
            SettingsBackup.decode(
                json.replace("\"blockQuic\": false", "\"blockQuic\": \"no\""),
            ),
        )
        assertNull(
            SettingsBackup.decode(
                json.replace("\"language\": \"ENGLISH\"", "\"language\": \"FRENCH\""),
            ),
        )
        assertNull(
            SettingsBackup.decode(
                json.replace("\"startMinute\": 1320", "\"startMinute\": 1440"),
            ),
        )
        assertNull(
            SettingsBackup.decode(
                json.replace("\"daysMask\": 31", "\"daysMask\": 0"),
            ),
        )
    }

    @Test
    fun rejectsUnknownFilterAndBadEntries() {
        val json = SettingsBackup.encode(sample)
        assertNull(
            SettingsBackup.decode(
                json.replace("\"adguard_dns\"", "\"unknown_list\""),
            ),
        )
        assertNull(
            SettingsBackup.decode(
                json.replace("\"example.com\"", "\"not a domain!!\""),
            ),
        )
        assertNull(
            SettingsBackup.decode(
                json.replace("\"com.example.app\"", "\"not a package\""),
            ),
        )
        // The adult extra source follows the family toggle; it is not a
        // separately restorable key.
        assertNull(
            SettingsBackup.decode(
                json.replace("\"stevenblack\"", "\"stevenblack_adult\""),
            ),
        )
    }

    @Test
    fun allowlistEntriesNormalizedAndDeduped() {
        val json = SettingsBackup.encode(sample).replace(
            "\"example.com\", \"sub.example.org\"",
            "\"EXAMPLE.com.\", \"example.com\"",
        )
        val decoded = SettingsBackup.decode(json)
        assertEquals(listOf("example.com"), decoded?.allowlist)
    }

    @Test
    fun rejectsOversizedAndDeeplyNested() {
        assertNull(SettingsBackup.decode(" ".repeat(SettingsBackup.MAX_BYTES + 1)))
        val nested = "[".repeat(50) + "]".repeat(50)
        assertNull(SettingsBackup.decode(nested))
    }

    @Test
    fun defaultsRoundTrip() {
        val defaults = SettingsBackupData(
            ui = UiSettings(),
            schedule = ScheduleConfig(),
            inspectionEnabled = true,
            filterEnabled = emptyMap(),
            allowlist = emptyList(),
            excludedPackages = emptyList(),
        )
        assertEquals(defaults, SettingsBackup.decode(SettingsBackup.encode(defaults)))
        assertTrue(SettingsBackup.encode(defaults).contains("\"schema\": 1"))
    }
}
