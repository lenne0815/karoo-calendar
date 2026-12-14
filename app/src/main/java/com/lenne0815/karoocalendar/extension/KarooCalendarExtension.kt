package com.lenne0815.karoocalendar.extension

import com.lenne0815.karoocalendar.BuildConfig
import io.hammerhead.karooext.extension.KarooExtension

class KarooCalendarExtension : KarooExtension("karoo-calendar", BuildConfig.VERSION_NAME) {
    override val types by lazy {
        listOf(
            CalendarDayDataType(extension),
        )
    }
}
