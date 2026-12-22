package com.nyx.nyxchat.ui.platform

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.text.BidiFormatter
import com.nyx.nyxchat.utils.PlatformContext
import java.util.Date
import java.util.Locale

@Composable
fun currentLocale(): Locale = LocalConfiguration.current.locales[0].inAppScript()

fun formatFileSize(context: PlatformContext, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

fun isolateBidi(text: String): String = BidiFormatter.getInstance().unicodeWrap(text)

fun formatMeasure(locale: Locale, amount: Int, unit: DurationUnit, width: DurationWidth): String {
    val measureUnit = when (unit) {
        DurationUnit.SECOND -> MeasureUnit.SECOND
        DurationUnit.MINUTE -> MeasureUnit.MINUTE
        DurationUnit.HOUR -> MeasureUnit.HOUR
        DurationUnit.DAY -> MeasureUnit.DAY
        DurationUnit.WEEK -> MeasureUnit.WEEK
    }
    val measureWidth = when (width) {
        DurationWidth.WIDE -> MeasureFormat.FormatWidth.WIDE
        DurationWidth.SHORT -> MeasureFormat.FormatWidth.SHORT
        DurationWidth.NARROW -> MeasureFormat.FormatWidth.NARROW
    }
    return MeasureFormat.getInstance(locale, measureWidth).format(Measure(amount, measureUnit))
}

fun formatRelativeMinutes(millis: Long, nowMillis: Long): String = DateUtils.getRelativeTimeSpanString(millis, nowMillis, DateUtils.MINUTE_IN_MILLIS).toString()

fun formatShortDateTime(context: PlatformContext, millis: Long): String = DateUtils.formatDateTime(
    context,
    millis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
)

fun formatShortDateWithYear(context: PlatformContext, millis: Long): String = DateUtils.formatDateTime(
    context,
    millis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
)

fun formatTimeOfDay(context: PlatformContext, millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))

fun is24HourClock(context: PlatformContext): Boolean = DateFormat.is24HourFormat(context)
