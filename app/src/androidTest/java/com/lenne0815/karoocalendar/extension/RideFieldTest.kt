package com.lenne0815.karoocalendar.extension

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.lenne0815.karoocalendar.calendar.CalendarIcsClient
import com.lenne0815.karoocalendar.calendar.CalendarRepository
import io.hammerhead.karooext.aidl.IHandler
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.ViewConfig
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RideFieldTest {
    @Test
    fun showsInitialStateThenRendersFastSyncThroughKarooEmitter() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("ride_field_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val body = CompletableDeferred<String>()
        val repository = CalendarRepository(prefs, Clock.systemDefaultZone(), object : CalendarIcsClient {
            override suspend fun fetch(url: String) = body.await()
        })
        repository.saveCalendarUrl("https://example.invalid/test.ics")
        val views = LinkedBlockingQueue<RemoteViews>()
        val emitter = ViewEmitter(context.packageName, object : IHandler.Stub() {
            override fun onNext(bundle: Bundle) {
                @Suppress("DEPRECATION")
                bundle.getParcelable<RemoteViews>("view")?.let { views.add(it) }
            }
            override fun onComplete() = Unit
            override fun onError(msg: String) = error(msg)
        })
        fun nextText(): String {
            val remote = requireNotNull(views.poll(8, TimeUnit.SECONDS)) { "Missing ride update" }
            var result = ""
            instrumentation.runOnMainSync {
                result = labels(remote.apply(context, FrameLayout(context)))
            }
            return result
        }
        try {
            val field = CalendarDayDataType("karoo-calendar") { repository }
            field.startView(context, ViewConfig(60 to 60, 480 to 740, 18), emitter)
            assertTrue(nextText().contains("AGENDA INCOMPLETE"))
            val day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
            body.complete(listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Test//EN",
                "BEGIN:VEVENT", "UID:field", "DTSTART;VALUE=DATE:$day", "SUMMARY:Day off",
                "END:VEVENT", "END:VCALENDAR").joinToString("\r\n"))
            val updated = nextText()
            assertTrue(updated, updated.contains("ALL DAY") && updated.contains("Day off") && updated.contains("SYNC "))
        } finally {
            emitter.cancel()
            prefs.edit().clear().commit()
        }
    }

    private fun labels(view: View): String = when (view) {
        is TextView -> view.text.toString()
        is ViewGroup -> (0 until view.childCount).joinToString(" ") { labels(view.getChildAt(it)) }
        else -> ""
    }
}
