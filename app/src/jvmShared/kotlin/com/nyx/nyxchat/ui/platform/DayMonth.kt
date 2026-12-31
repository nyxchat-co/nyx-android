package com.nyx.nyxchat.ui.platform

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** [millis] as a day and month, with the year when [withYear], as [locale], the app's language, writes it. */
fun formatDayAndMonth(millis: Long, locale: Locale, withYear: Boolean): String = SimpleDateFormat(dayMonthPattern(locale, withYear), locale).format(Date(millis))
