package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootReceiverTest {

    @Test
    fun toggleOnStartsOnEveryBootRegardlessOfPreviousState() {
        // Previous filtering state is not an input anymore: toggle on
        // + consent granted always starts, even if it was off/manual-
        // stopped before shutdown.
        assertTrue(BootReceiver.shouldStartOnBoot(toggleOn = true, consentGranted = true))
    }

    @Test
    fun toggleOffNeverStarts() {
        assertFalse(BootReceiver.shouldStartOnBoot(toggleOn = false, consentGranted = true))
    }

    @Test
    fun updateResumesOnlyIfWasOnWithConsent() {
        assertTrue(BootReceiver.shouldResumeAfterUpdate(wasOn = true, consentGranted = true))
        assertFalse(BootReceiver.shouldResumeAfterUpdate(wasOn = false, consentGranted = true))
        assertFalse(BootReceiver.shouldResumeAfterUpdate(wasOn = true, consentGranted = false))
    }

    @Test
    fun missingConsentNeverStarts() {
        assertFalse(BootReceiver.shouldStartOnBoot(toggleOn = true, consentGranted = false))
        assertFalse(BootReceiver.shouldStartOnBoot(toggleOn = false, consentGranted = false))
    }
}
