package com.nyx.nyxchat.ui.chat.reminder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.domain.reminder.ReminderRules
import com.nyx.nyxchat.ui.chat.components.RadioChoiceRow
import com.nyx.nyxchat.ui.chat.schedule.DatePickerStep
import com.nyx.nyxchat.ui.chat.schedule.PresetRow
import com.nyx.nyxchat.ui.chat.schedule.TimePickerStep
import com.nyx.nyxchat.ui.chat.schedule.utcDay
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * When a note reminds its owner: a date, a time and how it repeats, starting from [current] or, for
 * a note with no reminder, the next full hour. A time that is not ahead is refused here with the
 * sheet kept open, and again by the use case behind it.
 *
 * @param onSet the reminder chosen, strictly in the future when it was chosen
 */
@Composable
internal fun ReminderSheet(
    current: Reminder?,
    onSet: (Reminder) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val locale = currentLocale()
    val zone = remember { ZoneId.systemDefault() }
    val opened = remember { System.currentTimeMillis() }
    val initial = remember {
        val at = current?.let { ReminderRules.nextAfter(it, opened, zone) ?: it.at } ?: ReminderRules.defaultTime(opened, zone)
        Instant.ofEpochMilli(at).atZone(zone)
    }
    var step by rememberSaveable { mutableIntStateOf(STEP_MAIN) }
    var dayUtc by rememberSaveable { mutableLongStateOf(initial.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()) }
    var minuteOfDay by rememberSaveable { mutableIntStateOf(initial.hour * 60 + initial.minute) }
    var repeat by rememberSaveable { mutableStateOf(current?.repeat ?: ReminderRepeat.NONE) }
    // A repeating reminder keeps the date it began on, which a short month shows clamped (the 31st as the 28th), until the date is picked again
    val anchorDay = remember { current?.takeIf { it.repeat != ReminderRepeat.NONE }?.let { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() } }
    var dayPicked by rememberSaveable { mutableStateOf(false) }
    var refused by rememberSaveable { mutableStateOf(false) }

    val day = utcDay(dayUtc)
    val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)

    BottomSheetModal(
        title = stringResource(R.string.reminder_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        when (step) {
            STEP_MAIN -> FloatingSheetActions(
                modifier = Modifier.weight(1f, fill = false),
                buttons = {
                    GlassButton(
                        text = stringResource(R.string.reminder_set),
                        onClick = {
                            val keepsAnchor = anchorDay != null && !dayPicked && repeat != ReminderRepeat.NONE
                            val at = (if (keepsAnchor) anchorDay!! else day).atTime(time).atZone(zone).toInstant().toEpochMilli()
                            val reminder = Reminder(at, repeat)
                            if (keepsAnchor || ReminderRules.isAcceptable(reminder, System.currentTimeMillis())) onSet(reminder) else refused = true
                        },
                        fillMaxWidth = true,
                        icon = null,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                    FlatButton(
                        text = stringResource(R.string.button_cancel),
                        onClick = onDismiss,
                        fillMaxWidth = true,
                        size = ButtonSize.Medium,
                        fitOneLine = true,
                    )
                },
            ) {
                PresetRow(NyxIcons.CalendarMonth, stringResource(R.string.reminder_date), DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(day)) {
                    refused = false
                    step = STEP_DATE
                }
                PresetRow(NyxIcons.Clock, stringResource(R.string.reminder_time), formatTimeOfDay(rememberPlatformContext(), day.atTime(time).atZone(zone).toInstant().toEpochMilli())) {
                    refused = false
                    step = STEP_TIME
                }
                Text(
                    text = stringResource(R.string.reminder_repeat),
                    fontFamily = Inter,
                    fontSize = 14.sp,
                    color = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.padding(start = 20.dp, top = 12.dp, end = 20.dp),
                )
                Column(modifier = Modifier.selectableGroup()) {
                    ReminderRepeat.entries.forEach { option ->
                        RadioChoiceRow(label = stringResource(option.labelRes()), selected = option == repeat, onClick = { repeat = option })
                    }
                }
                if (refused) {
                    Text(
                        text = stringResource(R.string.schedule_past_time),
                        fontFamily = Inter,
                        fontSize = 14.sp,
                        color = NyxTheme.colors.errorText,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }

            STEP_DATE -> DatePickerStep(
                today = LocalDate.now(zone),
                pickedDay = dayUtc,
                onBack = { step = STEP_MAIN },
                onNext = {
                    dayUtc = it
                    dayPicked = true
                    step = STEP_MAIN
                },
            )

            else -> TimePickerStep(
                start = time,
                confirm = stringResource(R.string.editor_done),
                refusal = null,
                onBack = { step = STEP_MAIN },
                onConfirm = {
                    minuteOfDay = it.hour * 60 + it.minute
                    step = STEP_MAIN
                },
            )
        }
    }
}

private fun ReminderRepeat.labelRes(): Int = when (this) {
    ReminderRepeat.NONE -> R.string.reminder_repeat_never
    ReminderRepeat.DAILY -> R.string.reminder_repeat_daily
    ReminderRepeat.WEEKLY -> R.string.reminder_repeat_weekly
    ReminderRepeat.MONTHLY -> R.string.reminder_repeat_monthly
}

private const val STEP_MAIN = 0
private const val STEP_DATE = 1
private const val STEP_TIME = 2

/** Asks once whether exact reminders may be used: without them Android may deliver a reminder late, sometimes by hours. */
@Composable
internal fun ExactReminderSheet(
    onAllow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    BottomSheetModal(
        title = stringResource(R.string.reminder_exact_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
        scrollable = false,
    ) {
        FloatingSheetActions(
            modifier = Modifier.weight(1f, fill = false),
            buttons = {
                GlassButton(
                    text = stringResource(R.string.reminder_exact_allow),
                    onClick = onAllow,
                    fillMaxWidth = true,
                    icon = null,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.reminder_exact_later),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            },
        ) {
            Text(
                text = stringResource(R.string.reminder_exact_text),
                fontFamily = Inter,
                fontSize = 14.sp,
                color = NyxTheme.colors.contentSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}
