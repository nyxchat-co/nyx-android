package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.utils.PlatformContext
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Date
import java.util.Locale

@Composable
fun currentLocale(): Locale = LocalResourceLocale.current.inAppScript()

fun formatFileSize(context: PlatformContext, bytes: Long): String {
    val units = arrayOf("B", "kB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1000 && index < units.lastIndex) {
        value /= 1000
        index++
    }
    val format = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        maximumFractionDigits = if (index == 0 || value >= 100) {
            0
        } else if (value >= 10) {
            1
        } else {
            2
        }
    }
    return "${format.format(value)} ${units[index]}"
}

fun isolateBidi(text: String): String = "⁨$text⁩"

/** The words of the phone's `MeasureFormat`, which this JDK has no counterpart of, from the desktop's own plurals. */
fun formatMeasure(locale: Locale, amount: Int, unit: DurationUnit, width: DurationWidth): String {
    fun ofWidth(wide: Int, short: Int, narrow: Int) = when (width) {
        DurationWidth.WIDE -> wide
        DurationWidth.SHORT -> short
        DurationWidth.NARROW -> narrow
    }
    val words = when (unit) {
        DurationUnit.SECOND -> ofWidth(R.plurals.desktop_duration_second_wide, R.plurals.desktop_duration_second_short, R.plurals.desktop_duration_second_narrow)
        DurationUnit.MINUTE -> ofWidth(R.plurals.desktop_duration_minute_wide, R.plurals.desktop_duration_minute_short, R.plurals.desktop_duration_minute_narrow)
        DurationUnit.HOUR -> ofWidth(R.plurals.desktop_duration_hour_wide, R.plurals.desktop_duration_hour_short, R.plurals.desktop_duration_hour_narrow)
        DurationUnit.DAY -> ofWidth(R.plurals.desktop_duration_day_wide, R.plurals.desktop_duration_day_short, R.plurals.desktop_duration_day_narrow)
        DurationUnit.WEEK -> ofWidth(R.plurals.desktop_duration_week_wide, R.plurals.desktop_duration_week_short, R.plurals.desktop_duration_week_narrow)
    }
    return String.format(locale, AndroidResources.plural(words, amount, locale), amount)
}

fun formatRelativeMinutes(millis: Long, nowMillis: Long): String = formatDateAndTime(millis)

fun formatShortDateTime(context: PlatformContext, millis: Long): String = formatDateAndTime(millis)

fun formatShortDateWithYear(context: PlatformContext, millis: Long): String = formatLocale().let { locale ->
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withDecimalStyle(DecimalStyle.of(locale)).format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
}

/** The pattern of a day and month, with the year when [withYear], in the order and punctuation of [locale]. */
fun dayMonthPattern(locale: Locale, withYear: Boolean): String {
    // This JDK makes no pattern from a list of fields: the long date of the language holds the order and the punctuation
    val pattern = longDatePattern(locale).replace("MMMM", "MMM").replace("dd", "d")
    if (withYear) return pattern
    val fields = pattern.replace(quoted) { "_".repeat(it.value.length) }
    val dayAndMonth = fields.indexOfFirst { it in "dML" }..fields.indexOfLast { it in "dML" }
    return if (fields.indexOf('y') > dayAndMonth.last) pattern.substring(0, dayAndMonth.last + 1) else pattern.substring(dayAndMonth.first)
}

/** The pattern of a month with its year, the month named as it stands alone, in the order of [locale]. */
fun monthYearPattern(locale: Locale): String = longDatePattern(locale).replaceFirst(dayField, "").replace("MMMM", "LLLL").trim()

private fun longDatePattern(locale: Locale): String = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.LONG, null, IsoChronology.INSTANCE, locale)

private val quoted = Regex("'[^']*'")

/** The day and what follows it up to the next field. */
private val dayField = Regex("d+(?:'[^']*'|[^yML'])*")

fun formatTimeOfDay(context: PlatformContext, millis: Long): String = formatLocale().let { SimpleDateFormat(timePattern(it), it).format(Date(millis)) }

fun is24HourClock(context: PlatformContext): Boolean = countsTo24(shortTimePattern(ProcessLocale.computerFormats))

/** The short time of [language] on the clock of [computer]: the language says how a time is written, the computer whether it counts to 12 or to 24. */
internal fun timePattern(language: Locale, computer: Locale = ProcessLocale.computerFormats): String {
    val own = shortTimePattern(language)
    val to24 = countsTo24(shortTimePattern(computer))
    return when {
        countsTo24(own) == to24 -> own
        to24 -> "HH:mm"
        language.language == "ja" || language.language == "zh" -> "ah:mm"
        else -> "h:mm a"
    }
}

private fun formatDateAndTime(millis: Long): String {
    val locale = formatLocale()
    val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.MEDIUM, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)
    return SimpleDateFormat(pattern.replace(shortTimePattern(locale), timePattern(locale)), locale).format(Date(millis))
}

private fun shortTimePattern(locale: Locale): String = DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)

private fun countsTo24(pattern: String): Boolean = pattern.replace(quoted, "").any { it == 'H' || it == 'k' }

/** The desktop's date picker reads the process's default locale: there is no configuration to give it another. */
@Composable
fun InAppScriptConfiguration(content: @Composable () -> Unit) = content()

private fun formatLocale(): Locale = Locale.getDefault(Locale.Category.FORMAT).inAppScript()
