package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InspectionConsentTest {

    @Test
    fun `consent is needed only before first enabling without a CA`() {
        // Fresh install turning on: ask first.
        assertEquals(true, inspectionConsentNeeded(true, caGenerated = false, consentGiven = false))
        // Already agreed this session: proceed to generation.
        assertEquals(false, inspectionConsentNeeded(true, caGenerated = false, consentGiven = true))
        // Existing CA: toggle directly, no repeated consent.
        assertEquals(false, inspectionConsentNeeded(true, caGenerated = true, consentGiven = false))
        // Turning off never asks.
        assertEquals(false, inspectionConsentNeeded(false, caGenerated = false, consentGiven = false))
        assertEquals(false, inspectionConsentNeeded(false, caGenerated = true, consentGiven = false))
    }

    @Test
    fun `switch never reads on without a certificate`() {
        // After deletion (or before creation) the switch is off
        // even if a stale preference says on.
        assertEquals(false, inspectionToggleChecked(true, caGenerated = false))
        assertEquals(false, inspectionToggleChecked(false, caGenerated = false))
        assertEquals(false, inspectionToggleChecked(false, caGenerated = true))
        assertEquals(true, inspectionToggleChecked(true, caGenerated = true))
        // Re-enabling after deletion asks consent again: no CA,
        // no session consent left over from before the delete.
        assertEquals(
            true,
            inspectionConsentNeeded(true, caGenerated = false, consentGiven = false),
        )
    }

    @Test
    fun `import consent choices do exactly what they say`() {
        assertEquals(
            true,
            consentImportInspectionFlag(
                ConsentImportChoice.IMPORT_WITH_INSPECTION,
            ),
        )
        assertEquals(
            false,
            consentImportInspectionFlag(
                ConsentImportChoice.IMPORT_WITHOUT_INSPECTION,
            ),
        )
        // Cancel applies nothing at all — it must not import.
        assertNull(
            consentImportInspectionFlag(ConsentImportChoice.CANCEL_IMPORT),
        )
    }
}
