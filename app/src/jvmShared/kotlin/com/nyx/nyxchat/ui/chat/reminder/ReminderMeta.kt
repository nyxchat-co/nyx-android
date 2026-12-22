package com.nyx.nyxchat.ui.chat.reminder

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.domain.reminder.ReminderRules
import com.nyx.nyxchat.ui.chat.schedule.ScheduledMoment
import com.nyx.nyxchat.ui.chat.schedule.scheduledMoment
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.time.ZoneId

/**
 * What stands under a note that has a reminder: a bell and the next time it fires, "Today 14:30",
 * "Tomorrow 09:00", "Tue 09:00" within the week and the date after that, with a repeat glyph when it
 * comes back. The time follows the device's 12 or 24 hour setting.
 */
@Composable
internal fun ReminderMeta(reminder: Reminder, modifier: Modifier = Modifier) {
    val context = rememberPlatformContext()
    val locale = currentLocale()
    val shown = remember(reminder, locale) {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val at = ReminderRules.nextAfter(reminder, now, zone) ?: return@remember null
        scheduledMoment(at, now, zone, locale, WEEKDAY_SHORT) to formatTimeOfDay(context, at)
    }
    val (moment, time) = shown ?: return
    val label = when (moment) {
        is ScheduledMoment.Today -> stringResource(R.string.reminder_today, time)
        is ScheduledMoment.Tomorrow -> stringResource(R.string.reminder_tomorrow, time)
        is ScheduledMoment.Day -> stringResource(R.string.reminder_day, moment.day, time)
    }
    val tint = NyxTheme.colors.contentSecondary
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        NyxIcon(glyph = NyxIcons.Bell, contentDescription = null, tint = tint, modifier = Modifier.size(Dimensions.statusIconSize))
        Text(text = label, style = MaterialTheme.typography.bodySmall, color = tint)
        if (reminder.repeat != ReminderRepeat.NONE) {
            NyxIcon(glyph = NyxIcons.Repeat, contentDescription = null, tint = tint, modifier = Modifier.size(Dimensions.statusIconSize))
        }
    }
}

private const val WEEKDAY_SHORT = "ccc"
