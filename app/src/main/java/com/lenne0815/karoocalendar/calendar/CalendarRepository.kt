package com.lenne0815.karoocalendar.calendar

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate

class CalendarRepository internal constructor(
    private val prefs: SharedPreferences,
    private val clock: Clock,
    private val client: CalendarIcsClient,
    private val parser: IcsParser = IcsParser(),
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        Clock.systemDefaultZone(),
        CalendarHttpClient(context.applicationContext),
    )

    fun isConfigured(): Boolean = synchronized(settingsLock) { slots.any { calendarUrl(it).isNotBlank() } }

    fun saveCalendarUrl(url: String, slot: Int = 1) = saveCalendars(listOf(CalendarSetupChange(slot, url)))

    fun clearCalendarUrl(slot: Int = 1) = saveCalendars(listOf(CalendarSetupChange(slot, remove = true)))

    fun saveCalendars(changes: List<CalendarSetupChange>) = synchronized(settingsLock) {
        require(changes.map { it.slot }.distinct().size == changes.size) { "Duplicate calendar slot" }
        val validated = changes.map { change ->
            require(change.slot in slots) { "Invalid calendar slot" }
            require(!(change.remove && !change.url.isNullOrBlank())) { "Choose a URL or remove the calendar" }
            val name = change.name?.trim()
            require(name == null || name.length in 1..32) { "Calendar names must be 1 to 32 characters" }
            change.copy(url = change.url?.takeIf { it.isNotBlank() }?.let(CalendarUrl::validate), name = name)
        }
        val resultingUrls = slots.map { slot ->
            val change = validated.find { it.slot == slot }
            if (change?.remove == true) "" else change?.url ?: calendarUrl(slot)
        }.filter { it.isNotBlank() }
        require(resultingUrls.distinct().size == resultingUrls.size) { "This calendar is already configured" }
        require(validated.any { it.url != null || it.remove ||
            (it.name != null && calendarUrl(it.slot).isNotBlank()) }) { "Enter a calendar URL first" }

        val editor = prefs.edit()
        validated.forEach { change ->
            val slot = change.slot
            val newUrl = if (change.remove) "" else change.url ?: calendarUrl(slot)
            if (newUrl != calendarUrl(slot)) {
                editor.putString(key(KEY_URL, slot), newUrl)
                    .remove(key(KEY_CACHE, slot))
                    .remove(key(KEY_LAST_ATTEMPT, slot))
                    .remove(key(KEY_LAST_ERROR, slot))
                    .putLong(key(KEY_GENERATION, slot), generation(slot) + 1)
            }
            if (change.remove) editor.remove(key(KEY_NAME, slot))
            else change.name?.let { editor.putString(key(KEY_NAME, slot), it) }
        }
        editor.apply()
    }

    fun shouldRefresh(maxAgeMillis: Long = REFRESH_INTERVAL): Boolean = synchronized(settingsLock) {
        slots.any { needsRefresh(it, maxAgeMillis) }
    }

    private fun needsRefresh(slot: Int, maxAgeMillis: Long): Boolean {
        if (calendarUrl(slot).isBlank()) return false
        val cached = AgendaCacheCodec.decode(prefs.getString(key(KEY_CACHE, slot), null))
        val lastAttempt = prefs.getLong(key(KEY_LAST_ATTEMPT, slot), 0L)
        val latest = maxOf(cached?.lastSyncMillis ?: 0L, lastAttempt)
        val age = clock.millis() - latest
        return latest == 0L || age < 0 || age >= maxAgeMillis
    }

    fun snapshot(): AgendaSnapshot = synchronized(settingsLock) {
        val dayIso = LocalDate.now(clock).toString()
        val configuredSlots = slots.filter { calendarUrl(it).isNotBlank() }
        val caches = configuredSlots.associateWith { slot ->
            AgendaCacheCodec.decode(prefs.getString(key(KEY_CACHE, slot), null))
        }
        val statuses = configuredSlots.map { slot ->
            CalendarSyncStatus(slot, calendarName(slot), caches[slot]?.lastSyncMillis ?: 0L,
                prefs.getString(key(KEY_LAST_ERROR, slot), null), caches[slot]?.days?.containsKey(dayIso) == true)
        }
        val events = configuredSlots.flatMap { slot ->
            caches[slot]?.eventsFor(dayIso).orEmpty().map { event ->
                event.copy(sourceNames = if (configuredSlots.size > 1) listOf(calendarName(slot)) else emptyList())
            }
        }.groupBy { it.copy(sourceNames = emptyList()) }.map { (_, copies) ->
            copies.first().copy(sourceNames = copies.flatMap { it.sourceNames }.distinct())
        }.sortedWith(compareBy<CalendarEvent> { !it.allDay }.thenBy { it.startEpochMillis }.thenBy { it.title })
        AgendaSnapshot(
            dayIso, events,
            statuses.map { it.lastSyncMillis }.filter { it > 0L }.minOrNull() ?: 0L,
            statuses.mapNotNull { it.lastError }.distinct().joinToString(", ").ifBlank { null },
            configuredSlots.isNotEmpty(), statuses,
        )
    }

    suspend fun refreshToday(force: Boolean = true): AgendaSnapshot = withContext(Dispatchers.IO) {
        // Keep each feed independent: one failure must not discard the other calendar's data.
        refreshLock.withLock {
            for (slot in slots) {
                currentCoroutineContext().ensureActive()
                val request = synchronized(settingsLock) {
                    if (calendarUrl(slot).isBlank() || (!force && !needsRefresh(slot, REFRESH_INTERVAL))) null
                    else (calendarUrl(slot) to generation(slot)).also {
                        prefs.edit().putLong(key(KEY_LAST_ATTEMPT, slot), clock.millis()).apply()
                    }
                } ?: continue
                val (url, requestGeneration) = request
                try {
                    val day = LocalDate.now(clock)
                    val ics = client.fetch(CalendarUrl.withDateRange(url, day, CACHE_DAYS))
                    currentCoroutineContext().ensureActive()
                    val days = parser.parseDays(ics, day, CACHE_DAYS, clock.zone)
                    val encoded = AgendaCacheCodec.encode(days, clock.millis())
                    currentCoroutineContext().ensureActive()
                    synchronized(settingsLock) {
                        if (generation(slot) == requestGeneration && calendarUrl(slot) == url) {
                            prefs.edit().putString(key(KEY_CACHE, slot), encoded)
                                .remove(key(KEY_LAST_ERROR, slot)).apply()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    synchronized(settingsLock) {
                        if (generation(slot) == requestGeneration) {
                            prefs.edit().remove(key(KEY_LAST_ATTEMPT, slot)).apply()
                        }
                    }
                    throw cancelled
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    synchronized(settingsLock) {
                        if (generation(slot) == requestGeneration && calendarUrl(slot) == url) {
                            // Do not persist exception text: it can contain URLs or calendar contents.
                            prefs.edit().putString(key(KEY_LAST_ERROR, slot), error.javaClass.simpleName).apply()
                        }
                    }
                }
            }
            snapshot()
        }
    }

    private fun calendarName(slot: Int): String =
        prefs.getString(key(KEY_NAME, slot), null) ?: "Calendar $slot"
    private fun calendarUrl(slot: Int): String = prefs.getString(key(KEY_URL, slot), null).orEmpty()
    private fun generation(slot: Int): Long = prefs.getLong(key(KEY_GENERATION, slot), 0L)

    // Slot 1 deliberately retains the original keys so existing installations keep their data.
    private fun key(base: String, slot: Int): String = if (slot == 1) base else "${base}_$slot"

    companion object {
        private val settingsLock = Any()
        private val refreshLock = Mutex()
        private val slots = 1..2
        private const val REFRESH_INTERVAL = 15L * 60L * 1000L
        private const val PREFS_NAME = "calendar_prefs"
        private const val KEY_URL = "calendar_ics_url"
        private const val KEY_NAME = "calendar_name"
        private const val KEY_CACHE = "agenda_cache_json"
        private const val KEY_LAST_ERROR = "last_error"
        private const val KEY_LAST_ATTEMPT = "last_attempt"
        private const val KEY_GENERATION = "calendar_generation"
        const val CACHE_DAYS = 8
    }
}
