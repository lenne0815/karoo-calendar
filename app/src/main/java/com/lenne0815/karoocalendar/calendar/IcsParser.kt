package com.lenne0815.karoocalendar.calendar

import net.fortuna.ical4j.data.CalendarBuilder
import net.fortuna.ical4j.model.Date
import net.fortuna.ical4j.model.DateTime
import net.fortuna.ical4j.model.Recur
import net.fortuna.ical4j.model.TimeZoneRegistryFactory
import net.fortuna.ical4j.model.parameter.Value
import java.io.StringReader
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

class IcsParser {
    fun parseDay(ics: String, day: LocalDate, displayZone: ZoneId): List<CalendarEvent> {
        return parseDays(ics, day, 1, displayZone)[day.toString()].orEmpty()
    }

    fun parseDays(
        ics: String,
        firstDay: LocalDate,
        dayCount: Int,
        displayZone: ZoneId,
    ): Map<String, List<CalendarEvent>> {
        require(dayCount > 0) { "dayCount must be positive" }
        CalendarBuilder().build(StringReader(ics))
        val rawEvents = parseRawEvents(ics)
        val exceptionEvents = rawEvents.filter { it.recurrenceId != null }.groupBy { it.uid }
        val parsed = buildMap<String, MutableList<CalendarEvent>> {
            repeat(dayCount) { offset ->
                put(firstDay.plusDays(offset.toLong()).toString(), mutableListOf())
            }
        }

        rawEvents
            .filter { it.recurrenceId == null && !it.cancelled }
            .forEach { raw ->
                val exceptions = exceptionEvents[raw.uid].orEmpty()
                val exclusions = raw.exDateKeys(displayZone) + exceptions.mapNotNull { it.recurrenceIdKey(displayZone) }
                addToDays(
                    parsed,
                    expandRawEvent(raw, firstDay, dayCount, displayZone, exclusions.toSet()),
                    firstDay,
                    dayCount,
                    displayZone,
                )
            }

        exceptionEvents
            .values
            .flatten()
            .filterNot { it.cancelled }
            .forEach { raw ->
                addToDays(
                    parsed,
                    expandRawEvent(
                        raw.copy(rrule = null, exDates = emptyList()),
                        firstDay,
                        dayCount,
                        displayZone,
                        emptySet(),
                    ),
                    firstDay,
                    dayCount,
                    displayZone,
                )
            }

        return parsed.mapValues { (_, events) ->
            events
                .distinctBy { it.id }
                .sortedWith(compareBy<CalendarEvent> { !it.allDay }.thenBy { it.startEpochMillis }.thenBy { it.title })
        }
    }

    private fun expandRawEvent(
        raw: RawEvent,
        firstDay: LocalDate,
        dayCount: Int,
        displayZone: ZoneId,
        exclusions: Set<String>,
    ): List<CalendarEvent> {
        val seed = raw.toSeed(displayZone) ?: return emptyList()
        val targetStart = firstDay.atStartOfDay(displayZone)
        val targetEnd = firstDay.plusDays(dayCount.toLong()).atStartOfDay(displayZone)
        val rule = raw.rrule
        if (rule == null) {
            if (occurrenceKey(seed.start, seed.allDay) in exclusions) return emptyList()
            return if (overlaps(seed.start, seed.end, targetStart, targetEnd)) {
                listOf(seed.toCalendarEvent(occurrenceKey(seed.start, seed.allDay)))
            } else {
                emptyList()
            }
        }

        val duration = Duration.between(seed.start, seed.end)
        val allDayLength = ChronoUnit.DAYS.between(seed.start.toLocalDate(), seed.end.toLocalDate())
        val zone = TimeZoneRegistryFactory.getInstance().createRegistry()
            .getTimeZone(if (seed.start.zone == ZoneOffset.UTC) "Etc/UTC" else seed.start.zone.id)
        fun recurrenceDate(value: ZonedDateTime): Date =
            if (seed.allDay) Date(value.toLocalDate().format(DATE_FORMATTER))
            else DateTime(java.util.Date.from(value.toInstant()), requireNotNull(zone))

        val dates = rule.getDates(
            recurrenceDate(seed.start),
            recurrenceDate(targetStart.minusDays(duration.toDays() + 2).withZoneSameInstant(seed.start.zone)),
            recurrenceDate(targetEnd.withZoneSameInstant(seed.start.zone).plusDays(1)),
            if (seed.allDay) Value.DATE else Value.DATE_TIME,
            MAX_OCCURRENCES + 1,
        )
        require(dates.size <= MAX_OCCURRENCES) { "Too many calendar occurrences" }
        return dates.mapNotNull { date ->
            val start = if (seed.allDay) {
                LocalDate.parse(date.toString(), DATE_FORMATTER).atStartOfDay(displayZone)
            } else {
                Instant.ofEpochMilli(date.time).atZone(seed.start.zone)
            }
            // All-day lengths count local dates, not 24-hour blocks across a DST boundary.
            val end = if (seed.allDay) start.plusDays(allDayLength) else start.plus(duration)
            val key = occurrenceKey(start, seed.allDay)
            if (key !in exclusions && overlaps(start, end, targetStart, targetEnd)) {
                seed.copy(start = start, end = end).toCalendarEvent(key)
            } else {
                null
            }
        }
    }

    private fun addToDays(
        days: Map<String, MutableList<CalendarEvent>>,
        events: List<CalendarEvent>,
        firstDay: LocalDate,
        dayCount: Int,
        displayZone: ZoneId,
    ) {
        events.forEach { event ->
            repeat(dayCount) { offset ->
                val day = firstDay.plusDays(offset.toLong())
                val dayStart = day.atStartOfDay(displayZone)
                val dayEnd = day.plusDays(1).atStartOfDay(displayZone)
                if (overlaps(event.startInstant.atZone(displayZone), event.endInstant.atZone(displayZone), dayStart, dayEnd)) {
                    days[day.toString()]?.add(event)
                }
            }
        }
    }

    private fun parseRawEvents(ics: String): List<RawEvent> {
        val events = mutableListOf<RawEvent>()
        var insideEvent = false
        val current = mutableListOf<IcsProperty>()
        unfold(ics).forEach { line ->
            when (line.uppercase(Locale.US)) {
                "BEGIN:VEVENT" -> {
                    insideEvent = true
                    current.clear()
                }
                "END:VEVENT" -> {
                    if (insideEvent) {
                        toRawEvent(current.toList())?.let(events::add)
                    }
                    insideEvent = false
                    current.clear()
                }
                else -> if (insideEvent) {
                    parseProperty(line)?.let(current::add)
                }
            }
        }
        return events
    }

    private fun toRawEvent(properties: List<IcsProperty>): RawEvent? {
        val start = properties.firstOrNull { it.name == "DTSTART" } ?: return null
        val uid = properties.firstOrNull { it.name == "UID" }?.decodedValue()?.ifBlank { null }
            ?: "${start.value}-${properties.firstOrNull { it.name == "SUMMARY" }?.value.orEmpty()}"
        return RawEvent(
            uid = uid,
            title = properties.firstOrNull { it.name == "SUMMARY" }?.decodedValue()?.trim().orEmpty()
                .ifBlank { "Untitled" },
            start = start,
            end = properties.firstOrNull { it.name == "DTEND" },
            duration = properties.firstOrNull { it.name == "DURATION" }?.value?.let(::parseDuration),
            status = properties.firstOrNull { it.name == "STATUS" }?.value?.uppercase(Locale.US),
            rrule = properties.firstOrNull { it.name == "RRULE" }?.value?.let(::Recur),
            exDates = properties.filter { it.name == "EXDATE" },
            recurrenceId = properties.firstOrNull { it.name == "RECURRENCE-ID" },
        )
    }

    private fun RawEvent.toSeed(displayZone: ZoneId): EventSeed? {
        val startValue = parseDateValue(start, displayZone) ?: return null
        val startZoned = startValue.zoned
        val endZoned = when {
            end != null -> parseDateValue(end, displayZone)?.zoned
            duration != null -> startZoned.plus(duration)
            startValue.allDay -> startZoned.plusDays(1)
            else -> startZoned.plusHours(1)
        } ?: return null
        val fixedEnd = if (endZoned.isAfter(startZoned)) endZoned else {
            if (startValue.allDay) startZoned.plusDays(1) else startZoned.plusHours(1)
        }
        return EventSeed(
            uid = uid,
            title = title,
            start = startZoned,
            end = fixedEnd,
            allDay = startValue.allDay,
        )
    }

    private fun RawEvent.exDateKeys(displayZone: ZoneId): Set<String> =
        exDates.flatMap { prop ->
            prop.value.split(',').mapNotNull { value ->
                parseDateValue(prop.copy(value = value), displayZone)?.let { dateValue ->
                    occurrenceKey(dateValue.zoned, dateValue.allDay)
                }
            }
        }.toSet()

    private fun RawEvent.recurrenceIdKey(displayZone: ZoneId): String? =
        recurrenceId?.let { prop ->
            parseDateValue(prop, displayZone)?.let { occurrenceKey(it.zoned, it.allDay) }
        }

    private fun parseDateValue(prop: IcsProperty, displayZone: ZoneId): DateValue? {
        val value = prop.value.trim()
        val isDate = prop.params["VALUE"]?.equals("DATE", ignoreCase = true) == true || DATE_ONLY.matches(value)
        return runCatching {
            if (isDate) {
                val date = LocalDate.parse(value, DATE_FORMATTER)
                DateValue(date.atStartOfDay(displayZone), true)
            } else {
                val noUtc = value.removeSuffix("Z")
                val formatter = if (noUtc.length == 13) DATE_TIME_NO_SECONDS_FORMATTER else DATE_TIME_FORMATTER
                val local = LocalDateTime.parse(noUtc, formatter)
                val zone = when {
                    value.endsWith("Z") -> ZoneOffset.UTC
                    prop.params["TZID"] != null -> runCatching { ZoneId.of(prop.params.getValue("TZID")) }.getOrDefault(displayZone)
                    else -> displayZone
                }
                DateValue(local.atZone(zone), false)
            }
        }.getOrNull()
    }

    private fun parseDuration(value: String): Duration? = runCatching {
        if (value.startsWith("P") && value.endsWith("W")) {
            Duration.ofDays(value.substring(1, value.length - 1).toLong() * 7L)
        } else {
            Duration.parse(value)
        }
    }.getOrNull()

    private fun overlaps(start: ZonedDateTime, end: ZonedDateTime, targetStart: ZonedDateTime, targetEnd: ZonedDateTime): Boolean =
        start.toInstant().isBefore(targetEnd.toInstant()) && end.toInstant().isAfter(targetStart.toInstant())

    private fun EventSeed.toCalendarEvent(key: String): CalendarEvent =
        CalendarEvent(
            id = "$uid:$key",
            title = title,
            startEpochMillis = start.toInstant().toEpochMilli(),
            endEpochMillis = end.toInstant().toEpochMilli(),
            allDay = allDay,
        )

    private fun occurrenceKey(start: ZonedDateTime, allDay: Boolean): String =
        if (allDay) start.toLocalDate().toString() else start.toInstant().toEpochMilli().toString()

    private fun unfold(ics: String): List<String> {
        val out = mutableListOf<String>()
        ics.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEach { line ->
            if ((line.startsWith(" ") || line.startsWith("\t")) && out.isNotEmpty()) {
                out[out.lastIndex] = out.last() + line.drop(1)
            } else if (line.isNotBlank()) {
                out += line
            }
        }
        return out
    }

    private fun parseProperty(line: String): IcsProperty? {
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        val left = line.substring(0, colon)
        val parts = left.split(';')
        val name = parts.first().uppercase(Locale.US)
        val params = parts.drop(1).mapNotNull { raw ->
            val equals = raw.indexOf('=')
            if (equals <= 0) null else {
                raw.substring(0, equals).uppercase(Locale.US) to raw.substring(equals + 1).trim('"')
            }
        }.toMap()
        return IcsProperty(name, params, line.substring(colon + 1))
    }

    private fun IcsProperty.decodedValue(): String =
        value
            .replace("\\n", "\n")
            .replace("\\N", "\n")
            .replace("\\,", ",")
            .replace("\\;", ";")
            .replace("\\\\", "\\")

    private data class IcsProperty(
        val name: String,
        val params: Map<String, String>,
        val value: String,
    )

    private data class DateValue(
        val zoned: ZonedDateTime,
        val allDay: Boolean,
    )

    private data class RawEvent(
        val uid: String,
        val title: String,
        val start: IcsProperty,
        val end: IcsProperty?,
        val duration: Duration?,
        val status: String?,
        val rrule: Recur?,
        val exDates: List<IcsProperty>,
        val recurrenceId: IcsProperty?,
    ) {
        val cancelled: Boolean get() = status == "CANCELLED"
    }

    private data class EventSeed(
        val uid: String,
        val title: String,
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        val allDay: Boolean,
    )

    companion object {
        private const val MAX_OCCURRENCES = 10_000
        private val DATE_ONLY = Regex("\\d{8}")
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
        private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)
        private val DATE_TIME_NO_SECONDS_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmm", Locale.US)
    }
}
