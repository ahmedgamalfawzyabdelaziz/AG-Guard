package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBypassTest {

    @Test
    fun pruneDropsUninstalledAndOwnPackage() {
        val selected = setOf("com.game", "com.gone", "io.agguard")
        val installed = setOf("com.game", "io.agguard", "com.bank")
        assertEquals(
            setOf("com.game"),
            AppBypass.prune(selected, installed, ownPackage = "io.agguard"),
        )
    }

    @Test
    fun toggleAddsAndRemoves() {
        var selected = emptySet<String>()
        selected = AppBypass.toggled(selected, "com.game", excluded = true)
        selected = AppBypass.toggled(selected, "com.bank", excluded = true)
        assertEquals(setOf("com.game", "com.bank"), selected)
        selected = AppBypass.toggled(selected, "com.game", excluded = false)
        assertEquals(setOf("com.bank"), selected)
        // Re-excluding is idempotent.
        selected = AppBypass.toggled(selected, "com.bank", excluded = true)
        assertEquals(setOf("com.bank"), selected)
    }

    @Test
    fun searchMatchesLabelAndPackageCaseInsensitively() {
        val app = BypassApp("com.example.game", "Super Game")
        assertTrue(AppBypass.matches(app, ""))
        assertTrue(AppBypass.matches(app, "super"))
        assertTrue(AppBypass.matches(app, "EXAMPLE.GAME"))
        assertFalse(AppBypass.matches(app, "bank"))
    }
}
