package io.github.ahmedgamalfawzyabdelaziz.agguard.ca

import org.junit.Assert.assertEquals
import org.junit.Test

class CaManagerTest {

    @Test
    fun `inspection preference resolution preserves upgrades, fresh starts off`() {
        // Explicit choice always wins.
        assertEquals(true, resolveInspectionEnabled(stored = true, caGenerated = false))
        assertEquals(true, resolveInspectionEnabled(stored = true, caGenerated = true))
        assertEquals(false, resolveInspectionEnabled(stored = false, caGenerated = true))
        assertEquals(false, resolveInspectionEnabled(stored = false, caGenerated = false))
        // Never touched the toggle: an existing CA (upgrade) stays on,
        // a fresh install with no CA starts off.
        assertEquals(true, resolveInspectionEnabled(stored = null, caGenerated = true))
        assertEquals(false, resolveInspectionEnabled(stored = null, caGenerated = false))
    }

    @Test
    fun `effective state and backup export follow the certificate`() {
        // Stored preference true but no certificate (deleted or
        // never created): the switch reads off and the exported
        // backup writes inspectionEnabled false, not the raw true.
        assertEquals(false, effectiveInspectionEnabled(true, caGenerated = false))
        assertEquals(false, effectiveInspectionEnabled(false, caGenerated = true))
        assertEquals(false, effectiveInspectionEnabled(false, caGenerated = false))
        assertEquals(true, effectiveInspectionEnabled(true, caGenerated = true))
    }
}
