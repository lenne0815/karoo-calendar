package com.lenne0815.karoocalendar.calendar

import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate

internal object CalendarUrl {
    fun validate(value: String): String {
        val trimmed = value.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
        require(uri != null && uri.scheme == "https" && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawFragment == null) { "Use an https iCal URL" }
        return trimmed
    }

    fun withDateRange(url: String, startDay: LocalDate, days: Int): String {
        val uri = URI(url)
        // Google range parameters must roll forward even when a pasted URL includes old dates.
        if (!uri.host.equals("calendar.google.com", ignoreCase = true)) return url
        val parameters = uri.rawQuery.orEmpty().split('&').filter { parameter ->
            val key = URLDecoder.decode(parameter.substringBefore('='), "UTF-8")
            parameter.isNotBlank() && !key.equals("start-min", true) && !key.equals("start-max", true)
        } + listOf("start-min=$startDay", "start-max=${startDay.plusDays(days.toLong())}")
        return url.substringBefore('?') + "?" + parameters.joinToString("&")
    }
}
