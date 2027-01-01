package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.platform.inAppScript
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The day a scheduled message goes on, as the words of the screen choose it: today and tomorrow are
 * words of the app's own strings, the days after them a weekday name, and anything further a
 * date. The time of day is not here: it follows the clock set on the device.
 */
internal sealed interface ScheduledMoment {
    data object Today : ScheduledMoment

    data object Tomorrow : ScheduledMoment

    /** [day] is a weekday name with a capital, or a localized date a week or more away. */
    data class Day(val day: String) : ScheduledMoment
}

/**
 * [at] read on the calendar of [zone] against [now]. The locale is made script-explicit (Serbian
 * is Latin in the app, where the platform's default is Cyrillic), and a weekday is the standalone
 * form with its first letter titlecased, as the floating date's. [weekdayPattern] is `cccc` for the full
 * name and `ccc` for the short one.
 */
internal fun scheduledMoment(at: Long, now: Long, zone: ZoneId, locale: Locale, weekdayPattern: String = "cccc"): ScheduledMoment {
    val language = locale.inAppScript()
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(today, day)) {
        0L -> ScheduledMoment.Today
        1L -> ScheduledMoment.Tomorrow
        in 2L..6L -> ScheduledMoment.Day(DateTimeFormatter.ofPattern(weekdayPattern, language).format(day).replaceFirstChar { it.titlecase(language) })
        // The digits of the language, as the time beside it has
        else -> ScheduledMoment.Day(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(language).withDecimalStyle(DecimalStyle.of(language)).format(day))
    }
}

/** "Sends today at 17:00", "Sends tomorrow at 08:00", "Sends Monday at 08:00": [at] in the user's language and zone. */
@Composable
internal fun sendsAtText(at: Long, now: Long): String {
    val locale = currentLocale()
    val moment = remember(at, locale) { scheduledMoment(at, now, ZoneId.systemDefault(), locale) }
    val time = formatTimeOfDay(rememberPlatformContext(), at)
    return when (moment) {
        ScheduledMoment.Today -> stringResource(R.string.schedule_sends_today, time)
        ScheduledMoment.Tomorrow -> stringResource(R.string.schedule_sends_tomorrow, time)
        is ScheduledMoment.Day -> stringResource(R.string.schedule_sends_day, moment.day, time)
    }
}
