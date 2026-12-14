package com.lenne0815.karoocalendar.calendar

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class CalendarRepositoryTest {
    private val clock = Clock.fixed(Instant.parse("2026-06-22T08:00:00Z"), ZoneId.of("Europe/Berlin"))
    private val firstUrl = "https://example.com/first.ics"
    private val secondUrl = "https://example.com/second.ics"

    @Test
    fun changingCalendarClearsOldCacheAndResavingSameUrlPreservesIt() = runBlocking {
        val repository = repository { feed }
        repository.saveCalendarUrl(firstUrl)
        repository.refreshToday()
        repository.saveCalendarUrl(firstUrl)
        assertEquals(1, repository.snapshot().events.size)
        assertFalse(repository.shouldRefresh())

        repository.saveCalendarUrl(secondUrl)
        assertTrue(repository.snapshot().events.isEmpty())
        assertEquals(0L, repository.snapshot().lastSyncMillis)
        assertTrue(repository.shouldRefresh())
    }

    @Test
    fun discardsInFlightResponseAfterSwitchingAwayAndBack() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val repository = repository {
            started.complete(Unit)
            release.await()
            feed
        }
        repository.saveCalendarUrl(firstUrl)
        val refresh = async { repository.refreshToday() }
        started.await()
        repository.saveCalendarUrl(secondUrl)
        repository.saveCalendarUrl(firstUrl)
        release.complete(Unit)
        assertTrue(refresh.await().events.isEmpty())
        assertTrue(repository.shouldRefresh())
    }

    @Test
    fun discardsOldErrorsAfterCalendarIsCleared() = runBlocking {
        lateinit var repository: CalendarRepository
        repository = repository {
            repository.clearCalendarUrl()
            throw IOException("old request failed")
        }
        repository.saveCalendarUrl(firstUrl)
        val result = repository.refreshToday()
        assertFalse(result.configured)
        assertNull(result.lastError)
        assertTrue(result.events.isEmpty())
    }

    @Test
    fun failuresKeepCacheWithoutPersistingExceptionText() = runBlocking {
        var failure: Exception? = null
        val repository = repository {
            failure?.let { throw it }
            feed
        }
        repository.saveCalendarUrl(firstUrl)
        val original = repository.refreshToday()
        for (error in listOf(IOException("$firstUrl confidential content"), IllegalArgumentException("private event"))) {
            failure = error
            val snapshot = repository.refreshToday()
            assertEquals(original.events, snapshot.events)
            assertEquals(original.lastSyncMillis, snapshot.lastSyncMillis)
            assertEquals(error.javaClass.simpleName, snapshot.lastError)
        }
    }

    @Test
    fun cancelledRefreshPropagatesCancellationWithoutCacheError() = runBlocking {
        val repository = repository { throw CancellationException("cancelled") }
        repository.saveCalendarUrl(firstUrl)
        val result = runCatching { repository.refreshToday() }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertNull(repository.snapshot().lastError)
    }

    @Test
    fun normalizesEightDaysAndKeepsFutureDaysAvailableOffline() = runBlocking {
        val prefs = memoryPreferences()
        val client = object : CalendarIcsClient { override suspend fun fetch(url: String) = feed }
        val today = CalendarRepository(prefs, clock, client)
        today.saveCalendarUrl(firstUrl)
        today.refreshToday()
        val tomorrow = CalendarRepository(prefs, Clock.offset(clock, java.time.Duration.ofDays(1)), client)
        assertEquals(listOf("Daily ride"), tomorrow.snapshot().events.map { it.title })
        assertTrue(tomorrow.shouldRefresh())
        val lastDay = CalendarRepository(prefs, Clock.offset(clock, java.time.Duration.ofDays(7)), client)
        assertEquals(1, lastDay.snapshot().events.size)
        val outsideCache = CalendarRepository(prefs, Clock.offset(clock, java.time.Duration.ofDays(8)), client)
        assertTrue(outsideCache.snapshot().events.isEmpty())
    }

    @Test
    fun malformedIcsKeepsLastSuccessfulCache() = runBlocking {
        var body = feed
        val repository = repository { body }
        repository.saveCalendarUrl(firstUrl)
        val before = repository.refreshToday()
        body = "not an ICS calendar"
        val after = repository.refreshToday()
        assertEquals(before.events, after.events)
        assertEquals(before.lastSyncMillis, after.lastSyncMillis)
        assertNotNull(after.lastError)
    }

    @Test
    fun mergesTwoCalendarsChronologicallyWithSourceNames() = runBlocking {
        val repository = CalendarRepository(memoryPreferences(), clock, object : CalendarIcsClient {
            override suspend fun fetch(url: String) = if (url == firstUrl) feed else
                feed.replace("UID:daily", "UID:family").replace("Daily ride", "Family ride")
                    .replace("T100000", "T080000").replace("T110000", "T090000")
        })
        repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl, name = "Personal"),
            CalendarSetupChange(2, secondUrl, name = "Family")))
        val snapshot = repository.refreshToday()
        assertEquals(listOf("Family ride", "Daily ride"), snapshot.events.map { it.title })
        assertEquals(listOf(listOf("Family"), listOf("Personal")), snapshot.events.map { it.sourceNames })
        assertEquals(2, snapshot.calendars.size)
    }

    @Test
    fun deduplicatesSharedInvitationsWithoutLosingCalendarNames() = runBlocking {
        val repository = repository { feed }
        repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl), CalendarSetupChange(2, secondUrl)))
        val snapshot = repository.refreshToday()
        assertEquals(1, snapshot.events.size)
        assertEquals(listOf("Calendar 1", "Calendar 2"), snapshot.events.single().sourceNames)
    }

    @Test
    fun failureOfOneCalendarPreservesItsCacheAndUpdatesTheOther() = runBlocking {
        var failSecond = false
        val repository = CalendarRepository(memoryPreferences(), clock, object : CalendarIcsClient {
            override suspend fun fetch(url: String): String {
                if (url == secondUrl && failSecond) throw IOException("private failure")
                return if (url == firstUrl) feed.replace("Daily ride", if (failSecond) "Updated ride" else "Daily ride")
                else feed.replace("UID:daily", "UID:family").replace("Daily ride", "Family ride")
            }
        })
        repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl), CalendarSetupChange(2, secondUrl)))
        repository.refreshToday()
        failSecond = true
        val snapshot = repository.refreshToday()
        assertEquals(setOf("Updated ride", "Family ride"), snapshot.events.map { it.title }.toSet())
        assertNull(snapshot.calendars.first().lastError)
        assertEquals("IOException", snapshot.calendars.last().lastError)
        repository.clearCalendarUrl(2)
        assertEquals(listOf("Updated ride"), repository.snapshot().events.map { it.title })
        assertEquals(1, repository.snapshot().calendars.size)
    }

    @Test
    fun validatesBothUrlsBeforeSavingEitherAndRejectsDuplicateFeeds() {
        val repository = repository { feed }
        val invalid = runCatching { repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl),
            CalendarSetupChange(2, "http://invalid.example/feed"))) }
        assertTrue(invalid.isFailure)
        assertFalse(repository.isConfigured())
        val duplicate = runCatching { repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl),
            CalendarSetupChange(2, firstUrl))) }
        assertTrue(duplicate.isFailure)
        assertFalse(repository.isConfigured())
    }

    @Test
    fun blankSecondUrlPreservesItsSavedFeedAndRenamePreservesItsCache() = runBlocking {
        val repository = repository { feed }
        repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl), CalendarSetupChange(2, secondUrl)))
        repository.refreshToday()
        repository.saveCalendars(listOf(CalendarSetupChange(2, "", name = "Family")))
        assertEquals(2, repository.snapshot().calendars.size)
        assertEquals("Family", repository.snapshot().calendars.last().name)
        assertEquals(clock.millis(), repository.snapshot().calendars.last().lastSyncMillis)
    }

    @Test
    fun firstSyncFailureOfSecondCalendarIsShownAsPartial() = runBlocking {
        val repository = CalendarRepository(memoryPreferences(), clock, object : CalendarIcsClient {
            override suspend fun fetch(url: String): String {
                if (url == secondUrl) throw IOException("unavailable")
                return feed
            }
        })
        repository.saveCalendars(listOf(CalendarSetupChange(1, firstUrl), CalendarSetupChange(2, secondUrl)))
        val snapshot = repository.refreshToday()
        assertTrue(CalendarDisplay.rideSyncIndicator(snapshot, clock.instant(), clock.zone).startsWith("PARTIAL"))
        assertEquals(1, snapshot.events.size)
        assertFalse(repository.shouldRefresh())
    }

    @Test
    fun readsLegacySingleCalendarPreferencesWithoutMigrationLoss() {
        val prefs = memoryPreferences()
        val event = CalendarEvent("legacy", "Old cache", clock.millis(), clock.millis() + 3600000, false)
        prefs.edit().putString("calendar_ics_url", firstUrl)
            .putString("agenda_cache_json", AgendaCacheCodec.encode(mapOf("2026-06-22" to listOf(event)), clock.millis()))
            .apply()
        val repository = CalendarRepository(prefs, clock, object : CalendarIcsClient {
            override suspend fun fetch(url: String) = feed
        })
        assertEquals(listOf(event), repository.snapshot().events)
        assertEquals(1, repository.snapshot().calendars.single().slot)
    }

    @Test
    fun expiredCacheDoesNotReportTodaysAgendaAsAvailable() = runBlocking {
        val prefs = memoryPreferences()
        val client = object : CalendarIcsClient { override suspend fun fetch(url: String) = feed }
        val repository = CalendarRepository(prefs, clock, client)
        repository.saveCalendarUrl(firstUrl)
        repository.refreshToday()
        val later = Clock.offset(clock, java.time.Duration.ofDays(8))
        val snapshot = CalendarRepository(prefs, later, client).snapshot()
        assertEquals("NO DATA", CalendarDisplay.rideSyncIndicator(snapshot, later.instant(), later.zone))
    }

    @Test
    fun renameDoesNotEraseFailedSyncOrBypassRetryInterval() = runBlocking {
        val repository = repository { throw IOException() }
        repository.saveCalendarUrl(firstUrl)
        repository.refreshToday()
        repository.saveCalendars(listOf(CalendarSetupChange(1, name = "Home")))
        assertEquals("IOException", repository.snapshot().lastError)
        assertFalse(repository.shouldRefresh())
    }

    private fun repository(fetch: suspend () -> String) = CalendarRepository(
        memoryPreferences(), clock,
        object : CalendarIcsClient { override suspend fun fetch(url: String) = fetch() },
    )

    // Only the preferences operations used by the repository are supported; unexpected calls fail.
    private fun memoryPreferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        return Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString", "getLong" -> values[args[0]] ?: args[1]
                "edit" -> {
                    val changes = mutableMapOf<String, Any?>()
                    Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)) { proxy, edit, arguments ->
                        when (edit.name) {
                            "putString", "putLong" -> { changes[arguments[0] as String] = arguments[1]; proxy }
                            "remove" -> { changes[arguments[0] as String] = null; proxy }
                            "apply" -> { values.putAll(changes); null }
                            else -> error("Unexpected editor call: ${edit.name}")
                        }
                    }
                }
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
    }

    private val feed = """
        BEGIN:VCALENDAR
        VERSION:2.0
        PRODID:-//Karoo Calendar Tests//EN
        BEGIN:VEVENT
        UID:daily
        DTSTART;TZID=Europe/Berlin:20260622T100000
        DTEND;TZID=Europe/Berlin:20260622T110000
        RRULE:FREQ=DAILY;COUNT=10
        SUMMARY:Daily ride
        END:VEVENT
        END:VCALENDAR
    """.trimIndent().replace("\n", "\r\n")
}
