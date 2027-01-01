package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.ui.platform.inAppScript
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How long the floating date stays after the list stops moving. */
internal const val FLOATING_DATE_HIDE_DELAY_MS = 1_500L

/** How long after its last turn a wheel still counts as turning: the list starts to move a moment after the first. */
internal const val WHEEL_REST_MS = 200L

/** What the floating date pill says: a relative day the screen words from a string resource, or a ready text. */
internal sealed interface FloatingDate {
    data object Today : FloatingDate

    data object Yesterday : FloatingDate

    /** A weekday name or a localized date, already in the language asked for. */
    data class Text(val value: String) : FloatingDate
}

/**
 * The label for the day of [timestamp], read on the calendar of [zone] at [nowMillis]: Today,
 * Yesterday, the weekday for the days before that up to six back, and the localized date from a
 * week back on. A timestamp ahead of [nowMillis] by a day or more (a clock that is behind) is a
 * date, never a relative day.
 */
internal fun floatingDateLabel(timestamp: Long, nowMillis: Long, zone: ZoneId, locale: Locale): FloatingDate {
    val language = locale.inAppScript()
    val day = Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> FloatingDate.Today
        1L -> FloatingDate.Yesterday
        in 2L..6L -> FloatingDate.Text(DateTimeFormatter.ofPattern("cccc", language).format(day).replaceFirstChar { it.titlecase(language) })
        else -> FloatingDate.Text(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(language).format(day))
    }
}

/**
 * The day the top of the list shows: of the [visibleIndices] (positions in [rows]) the highest one
 * is the topmost on screen, since the list is reversed, and its day is that of the first separator
 * at or after it. Null when nothing visible has a separator above it (the encryption notice, an
 * item that is not a row).
 */
internal fun topmostDateTimestamp(rows: List<ChatRow>, visibleIndices: List<Int>): Long? {
    val top = visibleIndices.filter { it in rows.indices }.maxOrNull() ?: return null
    for (index in top until rows.size) {
        val row = rows[index]
        if (row is ChatRow.DateRow) return row.timestamp
    }
    return null
}

/** Whether a wheel or a trackpad is turning, from each of its [turns]. */
internal fun wheelTurning(turns: Flow<Unit>): Flow<Boolean> = turns
    .transformLatest {
        emit(true)
        delay(WHEEL_REST_MS)
        emit(false)
    }
    .onStart { emit(false) }
    .distinctUntilChanged()

/**
 * Whether the user is moving the list: from the moment a drag starts to the moment the list comes
 * to rest, a fling after it included. A scroll nobody dragged, such as the list following a new
 * message to the bottom, is not the user's, and is false here.
 *
 * @param dragged whether a finger is dragging the list, or a wheel is turning over it.
 * @param scrolling whether the list is moving for any reason.
 */
internal fun userScrolling(dragged: Flow<Boolean>, scrolling: Flow<Boolean>): Flow<Boolean> = flow {
    var byUser = false
    combine(dragged, scrolling) { drag, moving -> drag to moving }.collect { (drag, moving) ->
        if (drag) byUser = true
        if (!drag && !moving) byUser = false
        emit(byUser && (drag || moving))
    }
}.distinctUntilChanged()

/**
 * Whether the floating date is shown: at once when [scrolling] turns true, and
 * [FLOATING_DATE_HIDE_DELAY_MS] after it turns false, unless it turns true again first.
 */
internal fun floatingDateVisible(scrolling: Flow<Boolean>): Flow<Boolean> = scrolling
    .transformLatest { moving ->
        if (moving) {
            emit(true)
        } else {
            delay(FLOATING_DATE_HIDE_DELAY_MS)
            emit(false)
        }
    }
    .distinctUntilChanged()

/** What the floating pill shows, handed from the list to the screen that draws it over the blur source. */
internal data class FloatingPill(val date: FloatingDate? = null, val visible: Boolean = false)
