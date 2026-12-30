package com.nyx.nyxchat.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val ARRIVAL_MS = 190
private val ARRIVAL_EASING = EaseOut
private val ARRIVAL_RISE = 8.dp

/**
 * Which rows of the chat list have just arrived at its bottom, and how far each is into coming in.
 * One lives as long as the list does, so what is there at the first look never moves.
 *
 * @param openedAt when the list was first shown (epoch millis). The call log loads on its own, so a
 *   call older than this can turn up after the first look without having arrived.
 */
internal class RowArrivals(private val openedAt: Long) {
    private var seen: MutableSet<String>? = null
    private var failed: Set<String> = emptySet()
    private val moving = HashMap<String, Animatable<Float, AnimationVector1D>>()
    private val waiting = ArrayList<Set<String>>()

    /**
     * Takes in the [rows] the list is about to draw and returns the keys of those that come in moving:
     * none unless [animate].
     */
    fun take(rows: List<ChatRow>, animate: Boolean): Set<String> {
        val before = seen
        val arrived = if (before == null || !animate) emptySet() else arrivedRowKeys(rows, before, failed, openedAt)
        // Kept for good: a row that left the window or was filtered out has not arrived when it is back
        (before ?: HashSet<String>().also { seen = it }).apply { rows.forEach { add(it.key) } }
        failed = rows.mapNotNullTo(HashSet()) { row -> row.key.takeIf { row is ChatRow.MessageRow && row.isOwn && row.status == MessageStatus.FAILED } }
        if (arrived.isNotEmpty()) {
            // One value for all of them, so they move together
            val progress = Animatable(0f)
            arrived.forEach { moving[it] = progress }
            waiting += arrived
        }
        return arrived
    }

    /** How far the row of [key] is into coming in, 0 to 1; null for a row that is not moving. */
    fun progressOf(key: String): Animatable<Float, AnimationVector1D>? = moving[key]

    /**
     * Runs what [take] found. The clock does not wait for a row to be composed, so one that is
     * scrolled into view later stands still.
     */
    fun start(scope: CoroutineScope) {
        waiting.forEach { keys ->
            val progress = moving[keys.first()] ?: return@forEach
            scope.launch {
                progress.animateTo(1f, tween(ARRIVAL_MS, easing = ARRIVAL_EASING))
                keys.forEach(moving::remove)
            }
        }
        waiting.clear()
    }
}

/**
 * The keys of the messages, calls and system lines that are new at the bottom of [rows]: those not in
 * [seen] that stand below every one that is. A scheduled message waits under later arrivals, so it
 * does not end the search. A failed message of ours that is sent again comes back under another id,
 * so when one of [lastFailed] is gone, a new row of ours is that one and has not arrived.
 */
internal fun arrivedRowKeys(rows: List<ChatRow>, seen: Set<String>, lastFailed: Set<String>, openedAt: Long): Set<String> {
    val resent = lastFailed.isNotEmpty() && !rows.mapTo(HashSet()) { it.key }.containsAll(lastFailed)
    val arrived = HashSet<String>()
    for (row in rows) {
        if (row !is ChatRow.MessageRow && row !is ChatRow.CallRow && row !is ChatRow.SystemRow) continue
        if (row.key in seen) {
            if (row is ChatRow.MessageRow && row.scheduledAt != null) continue
            break
        }
        val old = row is ChatRow.CallRow && row.timestamp < openedAt
        val again = resent && row is ChatRow.MessageRow && row.isOwn
        if (!old && !again) arrived += row.key
    }
    return arrived
}

/** The [RowArrivals] of the list at [listState], fed with [rows] before they are drawn. */
@Composable
internal fun rememberRowArrivals(rows: List<ChatRow>, listState: LazyListState): RowArrivals {
    val arrivals = remember { RowArrivals(System.currentTimeMillis()) }
    val reduced = rememberMotionReduced()
    val scope = rememberCoroutineScope()
    remember(rows) {
        // Where the list stood before these rows. Not observed, or every scroll would recompose it
        val atLatest = Snapshot.withoutReadObservation { listState.firstVisibleItemIndex <= FOLLOW_LATEST_ANCHOR_INDEX }
        arrivals.take(rows, animate = atLatest && !reduced)
    }
    SideEffect { arrivals.start(scope) }
    return arrivals
}

/** Fades a row in while it rises into place. Read while drawing only, so a frame recomposes nothing. */
internal fun Modifier.arriving(progress: Animatable<Float, AnimationVector1D>?): Modifier = if (progress == null) {
    this
} else {
    graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * ARRIVAL_RISE.toPx()
    }
}
