package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test fun blankQueryMatchesAll() {
        assertTrue(matchesFilterQuery("AdGuard Base filter", ""))
        assertTrue(matchesFilterQuery("AdGuard Base filter", "  "))
    }
    @Test fun substringCaseInsensitive() {
        assertTrue(matchesFilterQuery("AdGuard Base filter", "base"))
        assertFalse(matchesFilterQuery("AdGuard Base filter", "cookie"))
    }
}
