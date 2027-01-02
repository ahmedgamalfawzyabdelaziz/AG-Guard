package io.github.ahmedgamalfawzyabdelaziz.agguard.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Responsive decisions across the width/font matrix: widths
 * 320/360/393/412/600dp, short height 480dp, effective font scales
 * 0.9/1/1.3/1.69/2/2.6 (system scale x in-app text size).
 */
class ResponsiveTest {

    private val widths = listOf(320, 360, 393, 412, 600)
    private val fontScales = listOf(0.9f, 1f, 1.3f, 1.69f, 2f, 2.6f)

    @Test
    fun heroNeverExceedsAvailableWidthOrHeightCap() {
        for (width in widths) {
            for (height in listOf(480, 640, 800, 360)) {
                val size = heroSizeDp(width - 24, height)
                assertTrue("hero $size > width $width", size <= width - 24)
                assertTrue(size <= 292)
                assertTrue(size >= 160)
            }
        }
        // Full size on a roomy phone, shrunk on narrow/short ones.
        assertEquals(292, heroSizeDp(412 - 40, 800))
        assertTrue(heroSizeDp(320 - 40, 800) < 292)
        assertTrue(heroSizeDp(600, 480) <= 250)
        assertTrue(heroSizeDp(600, 360) <= 188)
        // Split-screen sliver: below the 160 floor, never overflow.
        assertTrue(heroSizeDp(140, 800) <= 140)
        assertTrue(heroSizeDp(600, 240) <= 125)
    }

    @Test
    fun rowsStackWhenEffectiveWidthIsTooSmall() {
        // Comfortable: side by side.
        assertFalse(shouldStackRow(412, 1f))
        assertFalse(shouldStackRow(393, 1f))
        assertFalse(shouldStackRow(600, 1.3f))
        // Narrow phone at normal font stacks dual buttons.
        assertTrue(shouldStackRow(320, 1f))
        // Large effective font stacks even on wide phones.
        for (width in widths) {
            assertTrue(shouldStackRow(width, 2.6f))
            assertTrue(shouldStackRow(width, 2f))
        }
        assertTrue(shouldStackRow(393, 1.69f))
        // Monotonic: bigger font never un-stacks.
        for (width in widths) {
            var stacked = false
            for (scale in fontScales) {
                val now = shouldStackRow(width, scale)
                if (stacked) assertTrue(now)
                stacked = stacked || now
            }
        }
    }

    @Test
    fun paddingTightensOnlyOnNarrowPhones() {
        assertEquals(12, screenHorizontalPaddingDp(320))
        assertEquals(12, screenHorizontalPaddingDp(359))
        assertEquals(20, screenHorizontalPaddingDp(360))
        assertEquals(20, screenHorizontalPaddingDp(600))
        assertEquals(14, cardPaddingDp(320))
        assertEquals(18, cardPaddingDp(412))
    }

    @Test
    fun displayTextCapsOnlyBeyondLargeFont() {
        // Untouched at and below 1.3 effective scale.
        assertEquals(34f, cappedDisplaySp(34f, 0.9f), 0.001f)
        assertEquals(34f, cappedDisplaySp(34f, 1f), 0.001f)
        assertEquals(34f, cappedDisplaySp(34f, 1.3f), 0.001f)
        // Held at extreme scales so the wordmark fits a narrow phone:
        // effective rendered size stays at the 1.3-scale size.
        for (scale in listOf(1.69f, 2f, 2.6f)) {
            val rendered = cappedDisplaySp(34f, scale) * scale
            assertEquals(34f * 1.3f, rendered, 0.01f)
        }
    }

    @Test
    fun navLabelsAllShownUnlessNarrowOrLargeFont() {
        assertTrue(showAllNavLabels(393, 1f))
        assertTrue(showAllNavLabels(320, 1f))
        assertTrue(showAllNavLabels(600, 1.69f))
        assertFalse(showAllNavLabels(320, 1.3f))
        assertFalse(showAllNavLabels(393, 2f))
        for (width in widths) {
            assertFalse(showAllNavLabels(width, 2.6f))
        }
    }

    @Test
    fun fontSizeFactorsAreExactAndDefaultIsIdentity() {
        assertEquals(0.9f, AppFontSize.SMALL.factor, 0f)
        assertEquals(1.0f, AppFontSize.DEFAULT.factor, 0f)
        assertEquals(1.15f, AppFontSize.LARGE.factor, 0f)
        assertEquals(1.3f, AppFontSize.LARGER.factor, 0f)
        // Default settings render exactly as before the setting.
        assertEquals(AppFontSize.DEFAULT, UiSettings().fontSize)
        // Largest choice on largest system scale: no silent cap.
        assertEquals(2.6f, 2.0f * AppFontSize.LARGER.factor, 0.001f)
    }
}
