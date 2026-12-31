package com.nyx.nyxchat.ui.platform

import android.content.Context
import android.content.res.Configuration
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.LocaleList
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.text.BidiFormatter
import com.nyx.nyxchat.utils.PlatformContext
import java.util.Date
import java.util.Locale

@Composable
fun currentLocale(): Locale = LocalConfiguration.current.locales[0].inAppScript()

fun formatFileSize(context: PlatformContext, bytes: Long): String = Formatter.formatShortFileSize(context.inAppScript(), bytes)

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

fun formatRelativeMinutes(millis: Long, nowMillis: Long): String = inDefaultAppScript {
    DateUtils.getRelativeTimeSpanString(millis, nowMillis, DateUtils.MINUTE_IN_MILLIS).toString()
}

fun formatShortDateTime(context: PlatformContext, millis: Long): String = inDefaultAppScript {
    DateUtils.formatDateTime(
        context,
        millis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
}

fun formatShortDateWithYear(context: PlatformContext, millis: Long): String = inDefaultAppScript {
    DateUtils.formatDateTime(
        context,
        millis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
    )
}

/** The pattern of a day and month, with the year when [withYear], in the order and punctuation of [locale]. */
fun dayMonthPattern(locale: Locale, withYear: Boolean): String = DateFormat.getBestDateTimePattern(locale, if (withYear) "dMMMy" else "dMMM")

fun formatTimeOfDay(context: PlatformContext, millis: Long): String = DateFormat.getTimeFormat(context.inAppScript()).format(Date(millis))

fun is24HourClock(context: PlatformContext): Boolean = DateFormat.is24HourFormat(context)

/** [content] with [currentLocale] in its configuration, for what reads its locale there alone (the Material date picker). */
@Composable
fun InAppScriptConfiguration(content: @Composable () -> Unit) {
    val configuration = LocalConfiguration.current
    val locale = currentLocale()
    val inScript = remember(configuration, locale) { Configuration(configuration).apply { setLocales(LocaleList(locale)) } }
    CompositionLocalProvider(LocalConfiguration provides inScript, content = content)
}

private fun Context.inAppScript(): Context {
    val locale = resources.configuration.locales[0]
    val inScript = locale.inAppScript()
    if (inScript == locale) return this
    return createConfigurationContext(Configuration(resources.configuration).apply { setLocales(LocaleList(inScript)) })
}

/** [format] with the process's default locale in the app's script, for [DateUtils], which reads that one and takes no other. */
@Synchronized
private fun <T> inDefaultAppScript(format: () -> T): T {
    val default = Locale.getDefault()
    val inScript = default.inAppScript()
    if (inScript == default) return format()
    Locale.setDefault(inScript)
    try {
        return format()
    } finally {
        Locale.setDefault(default)
    }
}
