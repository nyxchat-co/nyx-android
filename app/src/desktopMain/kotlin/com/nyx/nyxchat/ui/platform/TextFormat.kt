package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.utils.PlatformContext
import java.text.DateFormat
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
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

fun formatMeasure(locale: Locale, amount: Int, unit: DurationUnit, width: DurationWidth): String {
    val number = NumberFormat.getIntegerInstance(locale).format(amount)
    val name = unit.name.lowercase()
    return when (width) {
        DurationWidth.WIDE -> if (amount == 1) "$number $name" else "$number ${name}s"
        DurationWidth.SHORT -> "$number ${shortName(unit)}"
        DurationWidth.NARROW -> "$number${shortName(unit).take(1)}"
    }
}

private fun shortName(unit: DurationUnit): String = when (unit) {
    DurationUnit.SECOND -> "sec"
    DurationUnit.MINUTE -> "min"
    DurationUnit.HOUR -> "hr"
    DurationUnit.DAY -> "day"
    DurationUnit.WEEK -> "wk"
}

fun formatRelativeMinutes(millis: Long, nowMillis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, formatLocale()).format(Date(millis))

fun formatShortDateTime(context: PlatformContext, millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, formatLocale()).format(Date(millis))

fun formatShortDateWithYear(context: PlatformContext, millis: Long): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(formatLocale()).format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))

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

fun formatTimeOfDay(context: PlatformContext, millis: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT, formatLocale()).format(Date(millis))

fun is24HourClock(context: PlatformContext): Boolean = !DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(0)).contains(Regex("(?i)am|pm"))

/** The desktop's date picker reads the process's default locale: there is no configuration to give it another. */
@Composable
fun InAppScriptConfiguration(content: @Composable () -> Unit) = content()

private fun formatLocale(): Locale = Locale.getDefault(Locale.Category.FORMAT).inAppScript()
