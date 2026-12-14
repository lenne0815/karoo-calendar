package com.lenne0815.karoocalendar.calendar

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class CalendarEvent(
    val id: String,
    val title: String,
    val startEpochMillis: Long,
    val endEpochMillis: Long,
    val allDay: Boolean,
    val sourceNames: List<String> = emptyList(),
) {
    val startInstant: Instant get() = Instant.ofEpochMilli(startEpochMillis)
    val endInstant: Instant get() = Instant.ofEpochMilli(endEpochMillis)

    fun overlaps(now: Instant): Boolean = !now.isBefore(startInstant) && now.isBefore(endInstant)
    fun isUpcoming(now: Instant): Boolean = startInstant.isAfter(now)
}

data class CachedAgenda(
    val days: Map<String, List<CalendarEvent>>,
    val lastSyncMillis: Long,
) {
    fun eventsFor(dayIso: String): List<CalendarEvent> = days[dayIso].orEmpty()
}

data class AgendaSnapshot(
    val dayIso: String,
    val events: List<CalendarEvent>,
    val lastSyncMillis: Long,
    val lastError: String?,
    val configured: Boolean,
    val calendars: List<CalendarSyncStatus> = emptyList(),
) {
    val missingDay: Boolean get() = calendars.any { !it.hasDay }

    companion object {
        fun empty(dayIso: String, configured: Boolean, lastError: String? = null): AgendaSnapshot =
            AgendaSnapshot(dayIso, emptyList(), 0L, lastError, configured)
    }
}

data class CalendarSyncStatus(
    val slot: Int,
    val name: String,
    val lastSyncMillis: Long,
    val lastError: String?,
    val hasDay: Boolean = lastSyncMillis > 0,
)

data class CalendarSetupChange(
    val slot: Int,
    val url: String? = null,
    val remove: Boolean = false,
    val name: String? = null,
)

object CalendarDisplay {
    private val timeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    fun eventTimeLabel(event: CalendarEvent, zone: ZoneId): String {
        if (event.allDay) return "All day"
        val start = event.startInstant.atZone(zone).format(timeFormatter)
        val end = event.endInstant.atZone(zone).format(timeFormatter)
        return "$start-$end"
    }

    fun eventSourceLabel(event: CalendarEvent): String = event.sourceNames.joinToString(" + ")

    fun allDayEvents(events: List<CalendarEvent>): List<CalendarEvent> =
        events.filter { it.allDay }
            .sortedWith(compareBy<CalendarEvent> { it.startEpochMillis }.thenBy { it.title })

    fun isNowEvent(event: CalendarEvent, now: Instant): Boolean =
        !event.allDay && event.overlaps(now)

    fun primaryEvent(events: List<CalendarEvent>, now: Instant): CalendarEvent? =
        events.asSequence()
            .filterNot { it.allDay }
            .firstOrNull { it.overlaps(now) }
            ?: events.asSequence()
                .filterNot { it.allDay }
                .firstOrNull { it.isUpcoming(now) }

    fun secondaryTimedEvents(
        events: List<CalendarEvent>,
        primary: CalendarEvent?,
        now: Instant,
    ): List<CalendarEvent> {
        val remaining = events.filter { !it.allDay && it != primary }
        return remaining
            .filter { it.endInstant.isAfter(now) }
            .sortedWith(compareBy<CalendarEvent> { !it.overlaps(now) }.thenBy { it.startEpochMillis })
    }

    fun statusLabel(snapshot: AgendaSnapshot, now: Instant, zone: ZoneId): String {
        if (snapshot.calendars.size > 1) {
            return snapshot.calendars.joinToString("\n") { calendar ->
                val single = AgendaSnapshot(snapshot.dayIso, emptyList(), calendar.lastSyncMillis, calendar.lastError, true, listOf(calendar))
                "${calendar.name}: ${rideSyncIndicator(single, now, zone)}"
            }
        }
        if (!snapshot.configured) return "No calendar configured"
        if (snapshot.lastSyncMillis <= 0L && snapshot.lastError != null) return snapshot.lastError
        if (snapshot.lastSyncMillis <= 0L) return "Not synced yet"
        if (snapshot.missingDay) return "No cached data for today"
        val syncTime = Instant.ofEpochMilli(snapshot.lastSyncMillis).atZone(zone).format(timeFormatter)
        val stale = now.toEpochMilli() - snapshot.lastSyncMillis > 30L * 60L * 1000L
        return when {
            snapshot.lastError != null -> "Cached, synced $syncTime (${snapshot.lastError})"
            stale -> "Stale, synced $syncTime"
            else -> "Synced $syncTime"
        }
    }

    fun rideSyncIndicator(snapshot: AgendaSnapshot, now: Instant, zone: ZoneId): String {
        if (!snapshot.configured) return "NO CAL"
        if (snapshot.lastSyncMillis <= 0L) return "NO SYNC"
        if (snapshot.missingDay && snapshot.calendars.none { it.hasDay }) return "NO DATA"
        val syncDateTime = Instant.ofEpochMilli(snapshot.lastSyncMillis).atZone(zone)
        val time = syncDateTime.format(timeFormatter)
        val datePrefix = if (syncDateTime.toLocalDate() == now.atZone(zone).toLocalDate()) {
            ""
        } else {
            "${syncDateTime.dayOfMonth}.${syncDateTime.monthValue}. "
        }
        val stale = now.toEpochMilli() - snapshot.lastSyncMillis > 30L * 60L * 1000L
        val prefix = when {
            snapshot.missingDay -> "PARTIAL"
            snapshot.lastError != null -> "CACHE"
            stale -> "STALE"
            else -> "SYNC"
        }
        return "$prefix $datePrefix$time"
    }
}
