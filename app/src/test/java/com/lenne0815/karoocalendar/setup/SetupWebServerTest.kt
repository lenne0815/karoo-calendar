package com.lenne0815.karoocalendar.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SetupWebServerTest {
    @Test
    fun servesSetupPageAndSavesHttpsCalendarUrl() {
        var savedUrl: String? = null
        var savedCallbackCount = 0
        val saved = CountDownLatch(1)
        val server = SetupWebServer(
            saveCalendars = { savedUrl = it.first().url },
            onSaved = { savedCallbackCount += 1; saved.countDown() },
            preferredPort = 0,
            token = "testtoken",
        )

        try {
            server.start()
            val setupUrl = "http://127.0.0.1:${server.port}${server.path}"

            val get = open(setupUrl, "GET")
            assertEquals(200, get.responseCode)
            assertTrue(get.inputStream.reader().readText().contains("Private iCal URL"))

            val calendarUrl = "https://calendar.google.com/calendar/ical/example%40group.calendar.google.com/private/basic.ics"
            val post = open(setupUrl, "POST")
            post.doOutput = true
            post.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            post.outputStream.use {
                it.write("calendarUrl=${formEncode(calendarUrl)}".toByteArray(StandardCharsets.UTF_8))
            }

            assertEquals(200, post.responseCode)
            val confirmation = post.inputStream.reader().readText()
            assertTrue(confirmation.contains("Saved on Karoo."))
            assertTrue(!confirmation.contains("Back</a>"))
            assertTrue(saved.await(2, TimeUnit.SECONDS))
            assertEquals(calendarUrl, savedUrl)
            assertEquals(1, savedCallbackCount)
            assertNull(server.port)
        } finally {
            server.stop()
        }
    }

    @Test
    fun rejectsNonHttpsCalendarUrl() {
        var savedUrl: String? = null
        val server = SetupWebServer(
            saveCalendars = { savedUrl = it.first().url },
            onSaved = {},
            preferredPort = 0,
            token = "testtoken",
        )

        try {
            server.start()
            val setupUrl = "http://127.0.0.1:${server.port}${server.path}"
            val post = open(setupUrl, "POST")
            post.doOutput = true
            post.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            post.outputStream.use {
                it.write("calendarUrl=${formEncode("http://example.com/basic.ics")}".toByteArray(StandardCharsets.UTF_8))
            }

            assertEquals(400, post.responseCode)
            assertNull(savedUrl)
        } finally {
            server.stop()
        }
    }

    @Test
    fun rejectsWrongTokenPath() {
        val server = SetupWebServer(
            saveCalendars = {},
            onSaved = {},
            preferredPort = 0,
            token = "testtoken",
        )

        try {
            server.start()
            val get = open("http://127.0.0.1:${server.port}/wrong", "GET")

            assertEquals(404, get.responseCode)
        } finally {
            server.stop()
        }
    }

    @Test
    fun malformedAndOversizedRequestsNeverSaveOrKillServer() {
        var saves = 0
        val server = SetupWebServer({ saves++ }, {}, 0, "testtoken")
        try {
            val port = server.start()
            val requests = listOf(
                "POST /testtoken HTTP/1.1\r\nContent-Length: 40000\r\n\r\n",
                "POST /testtoken HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
                "POST /testtoken HTTP/1.1\r\nContent-Length: nope\r\n\r\n",
                "POST /testtoken HTTP/1.1\r\nContent-Length: 99\r\n\r\nshort",
                "POST /testtoken HTTP/1.1\r\nContent-Length: 15\r\n\r\ncalendarUrl=%ZZ",
            )
            requests.forEach { request ->
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 2000
                    socket.getOutputStream().write(request.toByteArray())
                    socket.shutdownOutput()
                    assertTrue(socket.getInputStream().bufferedReader().readLine().contains("400"))
                }
            }
            assertEquals(0, saves)
            val get = open("http://127.0.0.1:$port/testtoken", "GET")
            assertEquals(200, get.responseCode)
            get.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun stopClosesPendingRequestsAndPreventsLateSaves() {
        var saves = 0
        val server = SetupWebServer({ saves++ }, {}, 0, "testtoken")
        try {
            Socket("127.0.0.1", server.start()).use { socket ->
                socket.soTimeout = 2000
                socket.getOutputStream().write("POST /testtoken HTTP/1.1\r\n".toByteArray())
                server.stop()
                val read = runCatching { socket.getInputStream().read() }
                assertTrue(read.isFailure || read.getOrNull() == -1)
                assertEquals(0, saves)
                assertNull(server.port)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun idleBrowserTimeoutDoesNotReachUncaughtExceptionHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val uncaught = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught.add(error) }
        val server = SetupWebServer({}, {}, 0, "testtoken")
        try {
            val port = server.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 7000
                socket.getOutputStream().write("GET /testtoken".toByteArray())
                assertEquals(-1, socket.getInputStream().read())
            }
            assertTrue(uncaught.isEmpty())
            val get = open("http://127.0.0.1:$port/testtoken", "GET")
            assertEquals(200, get.responseCode)
            get.disconnect()
        } finally {
            server.stop()
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test
    fun saveFailureDoesNotExposeExceptionOrPrivateUrl() {
        val server = SetupWebServer({ throw IllegalStateException("https://example.com/private-secret") }, {}, 0, "testtoken")
        try {
            val post = open("http://127.0.0.1:${server.start()}/testtoken", "POST")
            post.doOutput = true
            post.outputStream.use { it.write("calendarUrl=https%3A%2F%2Fexample.com%2Ffeed.ics".toByteArray()) }
            assertEquals(400, post.responseCode)
            val body = post.errorStream.reader().readText()
            assertTrue(body.contains("Unable to save calendar URL."))
            assertTrue(!body.contains("private-secret"))
            post.disconnect()
        } finally {
            server.stop()
        }
    }

    @Test
    fun savesTwoCalendarUrlsAndNamesInOneSubmission() {
        var changes = emptyList<com.lenne0815.karoocalendar.calendar.CalendarSetupChange>()
        val saved = CountDownLatch(1)
        val server = SetupWebServer({ changes = it }, { saved.countDown() }, 0, "testtoken")
        try {
            val post = open("http://127.0.0.1:${server.start()}/testtoken", "POST")
            post.doOutput = true
            val body = "calendarUrl=${formEncode("https://example.com/own.ics")}&name=Personal&" +
                "calendarUrl2=${formEncode("https://example.com/family.ics")}&name2=Family"
            post.outputStream.use { it.write(body.toByteArray()) }
            assertEquals(200, post.responseCode)
            assertTrue(saved.await(2, TimeUnit.SECONDS))
            assertEquals(listOf(1, 2), changes.map { it.slot })
            assertEquals(listOf("Personal", "Family"), changes.map { it.name })
            assertEquals("https://example.com/family.ics", changes.last().url)
        } finally {
            server.stop()
        }
    }

    private fun open(url: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 2_000
            readTimeout = 2_000
        }

    private fun formEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
