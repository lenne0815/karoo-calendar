package com.lenne0815.karoocalendar.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class IcsParserTest {
    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val parser = IcsParser()

    @Test
    fun parsesTimedEventForRequestedDay() {
        val events = parser.parseDay(
            calendar(
                """
                BEGIN:VEVENT
                UID:timed-1
                DTSTART;TZID=Europe/Berlin:20260622T083000
                DTEND;TZID=Europe/Berlin:20260622T091500
                SUMMARY:School run
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 22),
            zone,
        )

        assertEquals(1, events.size)
        assertEquals("School run", events.first().title)
        assertEquals(false, events.first().allDay)
        assertEquals(Instant.parse("2026-06-22T06:30:00Z").toEpochMilli(), events.first().startEpochMillis)
    }

    @Test
    fun parsesAllDayEventBeforeTimedEvents() {
        val events = parser.parseDay(
            calendar(
                """
                BEGIN:VEVENT
                UID:timed-2
                DTSTART;TZID=Europe/Berlin:20260622T120000
                DTEND;TZID=Europe/Berlin:20260622T130000
                SUMMARY:Lunch
                END:VEVENT
                BEGIN:VEVENT
                UID:all-day-1
                DTSTART;VALUE=DATE:20260622
                DTEND;VALUE=DATE:20260623
                SUMMARY:Family day
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 22),
            zone,
        )

        assertEquals(listOf("Family day", "Lunch"), events.map { it.title })
        assertTrue(events.first().allDay)
    }

    @Test
    fun expandsWeeklyRecurrenceAndExcludesDate() {
        val events = parser.parseDay(
            calendar(
                """
                BEGIN:VEVENT
                UID:weekly-1
                DTSTART;TZID=Europe/Berlin:20260601T180000
                DTEND;TZID=Europe/Berlin:20260601T190000
                RRULE:FREQ=WEEKLY;BYDAY=MO;COUNT=5
                EXDATE;TZID=Europe/Berlin:20260615T180000
                SUMMARY:Training
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 15),
            zone,
        )

        assertTrue(events.isEmpty())

        val next = parser.parseDay(
            calendar(
                """
                BEGIN:VEVENT
                UID:weekly-1
                DTSTART;TZID=Europe/Berlin:20260601T180000
                DTEND;TZID=Europe/Berlin:20260601T190000
                RRULE:FREQ=WEEKLY;BYDAY=MO;COUNT=5
                EXDATE;TZID=Europe/Berlin:20260615T180000
                SUMMARY:Training
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 22),
            zone,
        )

        assertEquals(1, next.size)
        assertEquals("Training", next.first().title)
    }

    @Test
    fun parsesMultipleDaysInOnePass() {
        val days = parser.parseDays(
            calendar(
                """
                BEGIN:VEVENT
                UID:day-1
                DTSTART;TZID=Europe/Berlin:20260622T070000
                DTEND;TZID=Europe/Berlin:20260622T080000
                SUMMARY:First day
                END:VEVENT
                BEGIN:VEVENT
                UID:day-2
                DTSTART;TZID=Europe/Berlin:20260624T090000
                DTEND;TZID=Europe/Berlin:20260624T100000
                SUMMARY:Third day
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 22),
            4,
            zone,
        )

        assertEquals(listOf("First day"), days.getValue("2026-06-22").map { it.title })
        assertEquals(emptyList<String>(), days.getValue("2026-06-23").map { it.title })
        assertEquals(listOf("Third day"), days.getValue("2026-06-24").map { it.title })
        assertEquals(emptyList<String>(), days.getValue("2026-06-25").map { it.title })
    }

    @Test
    fun includesMultiDayEventOnEveryOverlappedCachedDay() {
        val days = parser.parseDays(
            calendar(
                """
                BEGIN:VEVENT
                UID:multi-1
                DTSTART;TZID=Europe/Berlin:20260622T230000
                DTEND;TZID=Europe/Berlin:20260623T010000
                SUMMARY:Late ride
                END:VEVENT
                """.trimIndent(),
            ),
            LocalDate.of(2026, 6, 22),
            2,
            zone,
        )

        assertEquals(listOf("Late ride"), days.getValue("2026-06-22").map { it.title })
        assertEquals(listOf("Late ride"), days.getValue("2026-06-23").map { it.title })
    }


    @Test
    fun rejectsMalformedCalendar() {
        val result = runCatching {
            parser.parseDay("not an ics file", LocalDate.of(2026, 6, 22), zone)
        }

        assertTrue(result.isFailure)
    }

    @Test
    fun expandsFirstMondayAndLastWeekdayOfMonth() {
        val firstMonday = calendar("""
            BEGIN:VEVENT
            UID:monthly
            DTSTART;TZID=Europe/Berlin:20260601T090000
            DTEND;TZID=Europe/Berlin:20260601T100000
            RRULE:FREQ=MONTHLY;BYDAY=1MO
            SUMMARY:Monthly ride
            END:VEVENT
        """.trimIndent())
        assertEquals(1, parser.parseDay(firstMonday, LocalDate.of(2026, 7, 6), zone).size)
        assertTrue(parser.parseDay(firstMonday, LocalDate.of(2026, 7, 1), zone).isEmpty())

        val lastWeekday = firstMonday.replace("BYDAY=1MO", "BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1")
        assertEquals(1, parser.parseDay(lastWeekday, LocalDate.of(2026, 7, 31), zone).size)
        assertTrue(parser.parseDay(lastWeekday, LocalDate.of(2026, 7, 30), zone).isEmpty())
    }

    @Test
    fun expandsNegativeMonthDayAndYearlyMonthRule() {
        val feed = calendar("""
            BEGIN:VEVENT
            UID:month-end
            DTSTART;VALUE=DATE:20260131
            RRULE:FREQ=MONTHLY;BYMONTHDAY=-1
            SUMMARY:Month end
            END:VEVENT
            BEGIN:VEVENT
            UID:yearly
            DTSTART;VALUE=DATE:20260302
            RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=1MO
            SUMMARY:Annual ride
            END:VEVENT
        """.trimIndent())
        assertEquals(listOf("Month end"), parser.parseDay(feed, LocalDate.of(2026, 2, 28), zone).map { it.title })
        assertEquals(listOf("Annual ride"), parser.parseDay(feed, LocalDate.of(2027, 3, 1), zone).map { it.title })
    }

    @Test
    fun allDayRecurrenceDoesNotSpillIntoNextDayAcrossDst() {
        val feed = calendar("""
            BEGIN:VEVENT
            UID:dst-day
            DTSTART;VALUE=DATE:20260322
            DTEND;VALUE=DATE:20260323
            RRULE:FREQ=WEEKLY;COUNT=2
            SUMMARY:Sunday
            END:VEVENT
        """.trimIndent())
        val sunday = parser.parseDay(feed, LocalDate.of(2026, 3, 29), zone).single()
        assertEquals(Instant.parse("2026-03-29T22:00:00Z"), sunday.endInstant)
        assertTrue(parser.parseDay(feed, LocalDate.of(2026, 3, 30), zone).isEmpty())
    }

    @Test
    fun timedRecurrencePreservesLocalTimeAcrossDstAndHonorsCount() {
        val feed = calendar("""
            BEGIN:VEVENT
            UID:dst-time
            DTSTART;TZID=Europe/Berlin:20260322T090000
            DTEND;TZID=Europe/Berlin:20260322T100000
            RRULE:FREQ=WEEKLY;COUNT=2
            SUMMARY:Sunday ride
            END:VEVENT
        """.trimIndent())
        assertEquals(Instant.parse("2026-03-29T07:00:00Z"),
            parser.parseDay(feed, LocalDate.of(2026, 3, 29), zone).single().startInstant)
        assertTrue(parser.parseDay(feed, LocalDate.of(2026, 4, 5), zone).isEmpty())
    }

    @Test
    fun movedAndCancelledOccurrencesReplaceOriginals() {
        val feed = calendar("""
            BEGIN:VEVENT
            UID:exceptions
            DTSTART:20260601T080000Z
            DTEND:20260601T090000Z
            RRULE:FREQ=DAILY;UNTIL=20260603T080000Z
            SUMMARY:Original
            END:VEVENT
            BEGIN:VEVENT
            UID:exceptions
            RECURRENCE-ID:20260602T080000Z
            DTSTART:20260602T100000Z
            DTEND:20260602T110000Z
            SUMMARY:Moved
            END:VEVENT
            BEGIN:VEVENT
            UID:exceptions
            RECURRENCE-ID:20260603T080000Z
            DTSTART:20260603T080000Z
            STATUS:CANCELLED
            END:VEVENT
        """.trimIndent())
        assertEquals(listOf("Moved"), parser.parseDay(feed, LocalDate.of(2026, 6, 2), zone).map { it.title })
        assertTrue(parser.parseDay(feed, LocalDate.of(2026, 6, 3), zone).isEmpty())
        assertTrue(parser.parseDay(feed, LocalDate.of(2026, 6, 4), zone).isEmpty())
    }

    @Test
    fun allDayDurationUsesCalendarDaysAcrossBothClockChanges() {
        for (date in listOf("20260329", "20261025")) {
            val day = LocalDate.parse(date, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
            val body = calendar("BEGIN:VEVENT\nUID:day\nDTSTART;VALUE=DATE:$date\nDURATION:P1D\nEND:VEVENT")
            val event = parser.parseDay(body, day, zone).single()
            assertEquals(day.plusDays(1).atStartOfDay(zone).toInstant(), event.endInstant)
            assertTrue(parser.parseDay(body, day.plusDays(1), zone).isEmpty())
        }
    }

    @Test
    fun cancellationWithoutDtStartStillSuppressesOccurrence() {
        val body = calendar("""
            BEGIN:VEVENT
            UID:series
            DTSTART:20260622T080000Z
            RRULE:FREQ=DAILY;COUNT=2
            END:VEVENT
            BEGIN:VEVENT
            UID:series
            RECURRENCE-ID:20260623T080000Z
            STATUS:CANCELLED
            END:VEVENT
        """.trimIndent())
        assertTrue(parser.parseDay(body, LocalDate.of(2026, 6, 23), zone).isEmpty())
    }

    @Test
    fun additionalDatesRespectExclusionsAndDurationAndDoNotDuplicateTheSeed() {
        val body = calendar("""
            BEGIN:VEVENT
            UID:extras
            DTSTART:20260622T080000Z
            DTEND:20260622T083000Z
            RDATE:20260622T080000Z,20260623T080000Z,20260624T080000Z
            EXDATE:20260623T080000Z
            END:VEVENT
        """.trimIndent())
        val days = parser.parseDays(body, LocalDate.of(2026, 6, 22), 3, zone)
        assertEquals(listOf(1, 0, 1), days.values.map { it.size })
        assertEquals(Instant.parse("2026-06-24T08:30:00Z"), days.values.last().single().endInstant)
    }

    @Test
    fun alarmDurationAndTitleAreNotEventProperties() {
        val body = calendar("""
            BEGIN:VEVENT
            UID:alarm
            DTSTART;VALUE=DATE:20260622
            BEGIN:VALARM
            TRIGGER:-PT15M
            ACTION:EMAIL
            SUMMARY:Reminder
            DURATION:PT10M
            REPEAT:2
            END:VALARM
            END:VEVENT
        """.trimIndent())
        val event = parser.parseDay(body, LocalDate.of(2026, 6, 22), zone).single()
        assertEquals("Untitled", event.title)
        assertEquals(Instant.parse("2026-06-22T22:00:00Z"), event.endInstant)
    }

    private fun calendar(events: String): String =
        buildList {
            add("BEGIN:VCALENDAR")
            add("VERSION:2.0")
            add("PRODID:-//Karoo Calendar Tests//EN")
            addAll(events.lines())
            add("END:VCALENDAR")
        }.joinToString("\r\n")
}
