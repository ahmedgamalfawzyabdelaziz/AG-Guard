package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import org.junit.Assert.assertEquals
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
}
