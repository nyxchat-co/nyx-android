package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.inAppScript
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * When a scheduled message goes, as the words of the screen choose them: today and tomorrow are
 * words of the app's own strings, the days after them a weekday name, and anything further a
 * date. [time] is the time of day in the locale's own style.
 */
internal sealed interface ScheduledMoment {
    val time: String

    data class Today(override val time: String) : ScheduledMoment

    data class Tomorrow(override val time: String) : ScheduledMoment

    /** [day] is a weekday name with a capital, or a localized date a week or more away. */
    data class Day(val day: String, override val time: String) : ScheduledMoment
}

/**
 * [at] read on the calendar of [zone] against [now]. The locale is made script-explicit (Serbian
 * is Latin in the app, where the platform's default is Cyrillic), and a weekday is the standalone
 * form with its first letter titlecased, as the floating date's. [weekdayPattern] is `cccc` for the full
 * name and `ccc` for the short one.
 */
internal fun scheduledMoment(at: Long, now: Long, zone: ZoneId, locale: Locale, weekdayPattern: String = "cccc"): ScheduledMoment {
    val language = locale.inAppScript()
    val moment = Instant.ofEpochMilli(at).atZone(zone)
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(language).format(moment)
    val day = moment.toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(today, day)) {
        0L -> ScheduledMoment.Today(time)
        1L -> ScheduledMoment.Tomorrow(time)
        in 2L..6L -> ScheduledMoment.Day(DateTimeFormatter.ofPattern(weekdayPattern, language).format(day).replaceFirstChar { it.titlecase(language) }, time)
        else -> ScheduledMoment.Day(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(language).format(day), time)
    }
}

/** The time of day alone, in the locale's style: what the presets of the sheet show beside their names. */
internal fun scheduledTimeOfDay(at: Long, zone: ZoneId, locale: Locale): String = scheduledMoment(at, at, zone, locale).time

/** "Sends today at 17:00", "Sends tomorrow at 08:00", "Sends Monday at 08:00": [at] in the user's language and zone. */
@Composable
internal fun sendsAtText(at: Long, now: Long): String {
    val locale = currentLocale()
    val moment = remember(at, locale) { scheduledMoment(at, now, ZoneId.systemDefault(), locale) }
    return when (moment) {
        is ScheduledMoment.Today -> stringResource(R.string.schedule_sends_today, moment.time)
        is ScheduledMoment.Tomorrow -> stringResource(R.string.schedule_sends_tomorrow, moment.time)
        is ScheduledMoment.Day -> stringResource(R.string.schedule_sends_day, moment.day, moment.time)
    }
}
