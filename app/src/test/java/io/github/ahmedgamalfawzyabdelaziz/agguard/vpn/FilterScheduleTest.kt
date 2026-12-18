package io.github.ahmedgamalfawzyabdelaziz.agguard.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FilterScheduleTest {

    // 2026-12-14 is a Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0): LocalDateTime =
        LocalDateTime.of(2026, 12, day, hour, minute)

    private val weekdays = ScheduleConfig(
        enabled = true,
        startMinute = 8 * 60,
        endMinute = 22 * 60,
        daysMask = 0b0011111, // Mon-Fri
    )

    @Test
    fun disabledNeverActive() {
        assertFalse(
            FilterSchedule.isActiveAt(weekdays.copy(enabled = false), at(14, 10)),
        )
        assertNull(
            FilterSchedule.nextTransitionAfter(
                weekdays.copy(enabled = false), at(14, 10),
            ),
        )
    }

    @Test
    fun windowBoundariesStartInclusiveEndExclusive() {
        assertFalse(FilterSchedule.isActiveAt(weekdays, at(14, 7, 59)))
        assertTrue(FilterSchedule.isActiveAt(weekdays, at(14, 8, 0)))
        assertTrue(FilterSchedule.isActiveAt(weekdays, at(14, 21, 59)))
        assertFalse(FilterSchedule.isActiveAt(weekdays, at(14, 22, 0)))
    }

    @Test
    fun unselectedDaysInactive() {
        // Saturday 2026-12-19, Sunday 2026-12-20.
        assertFalse(FilterSchedule.isActiveAt(weekdays, at(19, 10)))
        assertFalse(FilterSchedule.isActiveAt(weekdays, at(20, 10)))
        assertTrue(FilterSchedule.isActiveAt(weekdays, at(18, 10))) // Friday
    }

    @Test
    fun overnightWindowBelongsToStartDay() {
        val nights = ScheduleConfig(
            enabled = true,
            startMinute = 22 * 60,
            endMinute = 6 * 60,
            daysMask = 0b0000001, // Monday night only
        )
        assertFalse(FilterSchedule.isActiveAt(nights, at(14, 21, 59)))
        assertTrue(FilterSchedule.isActiveAt(nights, at(14, 22, 0)))
        assertTrue(FilterSchedule.isActiveAt(nights, at(15, 5, 59))) // Tue morning
        assertFalse(FilterSchedule.isActiveAt(nights, at(15, 6, 0)))
        assertFalse(FilterSchedule.isActiveAt(nights, at(15, 23, 0))) // Tue night
        assertFalse(FilterSchedule.isActiveAt(nights, at(16, 3, 0))) // Wed morning
    }

    @Test
    fun equalStartEndMeansAllDay() {
        val allDay = ScheduleConfig(
            enabled = true, startMinute = 0, endMinute = 0,
            daysMask = 0b0000001,
        )
        assertTrue(FilterSchedule.isActiveAt(allDay, at(14, 0, 0)))
        assertTrue(FilterSchedule.isActiveAt(allDay, at(14, 23, 59)))
        assertFalse(FilterSchedule.isActiveAt(allDay, at(15, 0, 0)))
        assertEquals(
            at(15, 0, 0),
            FilterSchedule.nextTransitionAfter(allDay, at(14, 10)),
        )
    }

    @Test
    fun nextTransitionSkipsWeekend() {
        // Friday after close -> Monday 08:00.
        assertEquals(
            at(21, 8, 0),
            FilterSchedule.nextTransitionAfter(weekdays, at(18, 22, 0)),
        )
        // Inside window -> same day close.
        assertEquals(
            at(14, 22, 0),
            FilterSchedule.nextTransitionAfter(weekdays, at(14, 10)),
        )
        // Before window -> same day open.
        assertEquals(
            at(14, 8, 0),
            FilterSchedule.nextTransitionAfter(weekdays, at(14, 6)),
        )
    }

    @Test
    fun nextTransitionOvernight() {
        val nights = ScheduleConfig(
            enabled = true, startMinute = 22 * 60, endMinute = 6 * 60,
            daysMask = 0b1111111,
        )
        assertEquals(
            at(15, 6, 0),
            FilterSchedule.nextTransitionAfter(nights, at(14, 23)),
        )
        assertEquals(
            at(14, 22, 0),
            FilterSchedule.nextTransitionAfter(nights, at(14, 12)),
        )
    }

    @Test
    fun allDayEveryDayNeverTransitions() {
        val always = ScheduleConfig(
            enabled = true, startMinute = 0, endMinute = 0,
            daysMask = 0b1111111,
        )
        assertNull(FilterSchedule.nextTransitionAfter(always, at(14, 10)))
    }

    @Test
    fun validation() {
        assertTrue(weekdays.isValid())
        assertFalse(weekdays.copy(startMinute = 1440).isValid())
        assertFalse(weekdays.copy(endMinute = -1).isValid())
        assertFalse(weekdays.copy(daysMask = 0).isValid())
        assertTrue(weekdays.copy(enabled = false, daysMask = 0).isValid())
        assertFalse(weekdays.copy(daysMask = 128).isValid())
    }
}
