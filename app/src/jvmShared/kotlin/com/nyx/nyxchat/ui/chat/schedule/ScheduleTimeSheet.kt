package com.nyx.nyxchat.ui.chat.schedule

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.InAppScriptConfiguration
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatTimeOfDay
import com.nyx.nyxchat.ui.platform.is24HourClock
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext
import dev.chrisbanes.haze.HazeState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * When to send: "Later today" and "Tomorrow morning" in one tap, and a date and a time
 * picked in two steps. A time that is not in the future is refused here with the sheet kept open,
 * and again by the use case behind it, which does not trust a screen.
 *
 * @param onPick the time chosen, epoch millis, strictly in the future when it was chosen
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleTimeSheet(
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val locale = currentLocale()
    val zone = remember { ZoneId.systemDefault() }
    val opened = remember { System.currentTimeMillis() }
    var step by rememberSaveable { mutableIntStateOf(STEP_PRESETS) }
    var pickedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var refused by rememberSaveable { mutableStateOf(false) }

    BottomSheetModal(
        title = stringResource(R.string.schedule_sheet_title),
        onDismiss = onDismiss,
        modifier = modifier,
        hazeState = hazeState,
    ) {
        when (step) {
            STEP_PRESETS -> {
                Text(
                    text = stringResource(R.string.schedule_sheet_explainer),
                    fontFamily = Inter,
                    fontSize = 12.sp,
                    color = NyxTheme.colors.contentSecondary,
                    modifier = Modifier.padding(start = 8.dp, top = 4.dp, end = 8.dp, bottom = Dimensions.textGap),
                )
                ScheduleRules.laterToday(opened, zone)?.let { at ->
                    PresetRow(NyxIcons.Clock, stringResource(R.string.schedule_option_later_today), formatTimeOfDay(rememberPlatformContext(), at)) { pick(at, onPick) }
                }
                ScheduleRules.tomorrowMorning(opened, zone).let { at ->
                    PresetRow(NyxIcons.Sun, stringResource(R.string.schedule_option_tomorrow_morning), formatTimeOfDay(rememberPlatformContext(), at)) { pick(at, onPick) }
                }
                PresetRow(NyxIcons.CalendarMonth, stringResource(R.string.schedule_option_custom), null) { step = STEP_DATE }
            }

            STEP_DATE -> DatePickerStep(
                today = Instant.ofEpochMilli(opened).atZone(zone).toLocalDate(),
                pickedDay = pickedDay,
                onBack = { step = STEP_PRESETS },
                onNext = {
                    pickedDay = it
                    refused = false
                    step = STEP_TIME
                },
            )

            else -> {
                val day = remember(pickedDay) { pickedDay?.let(::utcDay) ?: LocalDate.now(zone) }
                // The next full hour, or 8:00 for a day that is not today
                val start = remember(day) {
                    val nowLocal = Instant.ofEpochMilli(opened).atZone(zone)
                    if (day == nowLocal.toLocalDate()) nowLocal.plusHours(1).truncatedTo(ChronoUnit.HOURS).toLocalTime() else LocalTime.of(ScheduleRules.TOMORROW_MORNING_HOUR, 0)
                }
                TimePickerStep(
                    start = start,
                    confirm = stringResource(R.string.schedule_picker_confirm),
                    refusal = stringResource(R.string.schedule_past_time).takeIf { refused },
                    onBack = { step = STEP_DATE },
                    onConfirm = { time ->
                        val at = day.atTime(time).atZone(zone).toInstant().toEpochMilli()
                        if (ScheduleRules.isAcceptable(at, System.currentTimeMillis())) onPick(at) else refused = true
                    },
                )
            }
        }
    }
}

/** The day a date picker's UTC midnight [millis] names. */
internal fun utcDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

/**
 * The date step of a time sheet: a month to pick a day from, today on, then Next with the day as the
 * picker's UTC midnight in millis.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DatePickerStep(today: LocalDate, pickedDay: Long?, onBack: () -> Unit, onNext: (Long) -> Unit) {
    val todayUtc = remember(today) { today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
    val dates = remember(todayUtc) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis >= todayUtc
            override fun isSelectableYear(year: Int): Boolean = year >= today.year
        }
    }
    InAppScriptConfiguration {
        val state = rememberDatePickerState(initialSelectedDateMillis = pickedDay ?: todayUtc, selectableDates = dates)
        Text(
            text = stringResource(R.string.schedule_picker_date_title),
            fontFamily = Inter,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = NyxTheme.colors.content,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        // The list of years lies over the days and is filled with this colour, so it cannot be a translucent one
        val fill = if (LocalModalLook.current.isWindow) MaterialTheme.colorScheme.surface else NyxTheme.colors.sheetGlass.copy(alpha = 1f)
        DatePicker(
            state = state,
            modifier = Modifier.clip(RoundedCornerShape(12.dp)),
            title = null,
            headline = null,
            showModeToggle = false,
            colors = DatePickerDefaults.colors(containerColor = fill),
        )
        PickerButtons(
            confirm = stringResource(R.string.schedule_picker_next),
            enabled = state.selectedDateMillis != null,
            onBack = onBack,
            onConfirm = { state.selectedDateMillis?.let(onNext) },
        )
    }
}

/** The time step of a time sheet: a clock to set from [start], [refusal] under it when the time was refused, and the [confirm] button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimePickerStep(start: LocalTime, confirm: String, refusal: String?, onBack: () -> Unit, onConfirm: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute, is24Hour = is24HourClock(rememberPlatformContext()))
    Text(
        text = stringResource(R.string.schedule_picker_time_title),
        fontFamily = Inter,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        color = NyxTheme.colors.content,
        modifier = Modifier.padding(horizontal = 20.dp),
    )
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = Dimensions.spacingMedium), horizontalArrangement = Arrangement.Center) {
        TimePicker(state = state)
    }
    if (refusal != null) {
        Text(
            text = refusal,
            fontFamily = Inter,
            fontSize = 14.sp,
            color = NyxTheme.colors.errorText,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
    PickerButtons(confirm = confirm, enabled = true, onBack = onBack, onConfirm = { onConfirm(LocalTime.of(state.hour, state.minute)) })
}

/** A preset is offered only for a time that is still ahead, but the clock may have moved since the sheet opened. */
private fun pick(at: Long, onPick: (Long) -> Unit) {
    if (ScheduleRules.isAcceptable(at, System.currentTimeMillis())) onPick(at)
}

@Composable
internal fun PresetRow(icon: NyxGlyph, label: String, detail: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = Dimensions.minTouchTarget)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NyxIcon(glyph = icon, contentDescription = null, tint = NyxTheme.colors.content)
        Text(text = label, fontFamily = Inter, fontSize = 16.sp, color = NyxTheme.colors.content, modifier = Modifier.weight(1f))
        if (detail != null) Text(text = detail, fontFamily = Inter, fontSize = 14.sp, color = NyxTheme.colors.contentSecondary)
    }
}

@Composable
private fun PickerButtons(confirm: String, enabled: Boolean, onBack: () -> Unit, onConfirm: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .padding(top = Dimensions.spacingSmall, bottom = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
    ) {
        GlassButton(
            text = confirm,
            onClick = onConfirm,
            enabled = enabled,
            fillMaxWidth = true,
            icon = null,
            size = ButtonSize.Medium,
            fitOneLine = true,
        )
        FlatButton(
            text = stringResource(R.string.button_cancel),
            onClick = onBack,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
            fitOneLine = true,
        )
    }
}

private const val STEP_PRESETS = 0
private const val STEP_DATE = 1
private const val STEP_TIME = 2
