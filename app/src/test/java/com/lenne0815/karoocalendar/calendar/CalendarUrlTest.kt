package com.lenne0815.karoocalendar.calendar

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CalendarUrlTest {
    private val day = LocalDate.of(2026, 9, 12)

    @Test
    fun replacesOutdatedGoogleRangeAndPreservesOtherQueryParameters() {
        val base = "https://calendar.google.com/calendar/ical/example/basic.ics"
        assertEquals("$base?token=a%2Bb&start-min=2026-09-12&start-max=2026-09-20",
            CalendarUrl.withDateRange("$base?start-min=2020-01-01&token=a%2Bb&start-max=2020-01-02", day, 8))
        assertEquals("$base?start-min=2026-09-12&start-max=2026-09-20",
            CalendarUrl.withDateRange(base, day, 8))
    }

    @Test
    fun leavesOtherProvidersSignedUrlsUnchanged() {
        val url = "https://example.com/calendar.ics?signature=a%2Bb"
        assertEquals(url, CalendarUrl.withDateRange(url, day, 8))
    }

    @Test
    fun validatesWithoutLeakingInputInErrors() {
        listOf("http://example.com/secret", "https://", "https://bad host/secret",
            "https://user:secret@example.com/feed", "https://example.com/feed#secret").forEach { url ->
            val result = runCatching { CalendarUrl.validate(url) }
            assertTrue(result.isFailure)
            assertEquals("Use an https iCal URL", result.exceptionOrNull()?.message)
        }
        assertEquals("https://example.com/feed", CalendarUrl.validate(" https://example.com/feed "))
    }
}
