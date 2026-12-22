package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ReactionChipUi
import com.nyx.nyxchat.ui.chat.ReactionRow
import com.nyx.nyxchat.ui.chat.ReactionStripUi
import com.nyx.nyxchat.ui.chat.reactionRowOf
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * A bubble with its reactions overlapping the bottom edge: the row's vertical centre sits on
 * the edge, inset from the bubble's end corner when it is ours and from its start corner when it is
 * incoming, so the chips grow inward, away from the screen edge. Only the half that
 * hangs below the bubble is reserved as space, and it grows in when the first reaction comes.
 *
 * The row never makes the bubble wider; the overlay only reports the room the row needs when it
 * reaches past a short bubble, so the chips beyond it can be touched.
 *
 * @param strip the reactions; null draws the bubble alone.
 * @param onShowReactors opens the sheet that names who reacted, on the tab of the emoji that was
 *   long pressed, or on "All" for the "+N" chip; null in a chat of two, where it is obvious.
 */
@Composable
internal fun ReactionOverlay(
    strip: ReactionStripUi?,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    onShowReactors: ((String?) -> Unit)? = null,
    sent: Boolean = false,
    bubble: @Composable () -> Unit,
) {
    val reducedMotion = rememberMotionReduced()
    val hang by animateDpAsState(
        targetValue = if (strip != null) Dimensions.reactionChipHeight / 2 else 0.dp,
        animationSpec = if (reducedMotion) snap() else tween(HANG_MILLIS),
        label = "reactionHang",
    )
    val present = remember { strip?.chips?.map { it.emoji }?.toSet().orEmpty() }
    if (strip == null) {
        Box(modifier = modifier.padding(bottom = hang)) { bubble() }
        return
    }
    BoxWithConstraints(modifier = modifier.padding(bottom = hang)) {
        val row = remember(strip, maxWidth) { reactionRowOf(strip.chips, (maxWidth - Dimensions.reactionStripInset + Dimensions.contentPaddingHorizontal - Dimensions.reactionRowScreenMargin).value) }
        val inset = Dimensions.reactionStripInset
        val chipHang = Dimensions.reactionChipHeight / 2
        Layout(
            content = {
                GlassBackdrop { bubble() }
                ReactionStrip(
                    row = row,
                    present = present,
                    reducedMotion = reducedMotion,
                    onToggle = onToggle,
                    onShowReactors = onShowReactors,
                )
            },
        ) { measurables, constraints ->
            val bubblePlaceable = measurables[0].measure(constraints)
            val stripPlaceable = measurables[1].measure(Constraints())
            // The touch slots add half a gap on each side of the row, which is not part of the look.
            val insetPx = (inset - Dimensions.messageRowSpacing / 2).roundToPx()
            val reach = if (sent) stripPlaceable.width + insetPx - bubblePlaceable.width else 0
            val shift = reach.coerceIn(0, constraints.maxWidth - bubblePlaceable.width)
            val width = if (sent) bubblePlaceable.width + shift else (insetPx + stripPlaceable.width).coerceIn(bubblePlaceable.width, constraints.maxWidth)
            val stripX = if (sent) width - insetPx - stripPlaceable.width else insetPx
            layout(width, bubblePlaceable.height) {
                bubblePlaceable.placeRelative(if (sent) width - bubblePlaceable.width else 0, 0)
                stripPlaceable.placeRelative(stripX, bubblePlaceable.height + chipHang.roundToPx() - stripPlaceable.height)
            }
        }
    }
}

/**
 * The row of chips: one for each emoji it shows, with the number of people who hold it when that is
 * more than one, and a "+N" for the emoji left out. A tap on a
 * chip sets that reaction as ours, replaces ours with it, or takes ours back when the chip is ours.
 * Each chip is 48 dp tall and as wide as itself plus a gap to touch and 20 dp to look at.
 */
@Composable
private fun ReactionStrip(
    row: ReactionRow,
    present: Set<String>,
    reducedMotion: Boolean,
    onToggle: (String) -> Unit,
    onShowReactors: ((String?) -> Unit)?,
) {
    val labels = row.shown.map { reactionLabel(it) }
    val moreLabel = if (row.hidden > 0) pluralStringResource(R.plurals.reaction_overflow_more, row.hidden, row.hidden) else null
    val summary = stringResource(R.string.reactions_container, (labels + listOfNotNull(moreLabel)).joinToString(", "))
    Row(
        modifier = Modifier.semantics { contentDescription = summary },
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        row.shown.forEachIndexed { index, chip ->
            val visible = remember(chip.emoji) { MutableTransitionState(chip.emoji in present).apply { targetState = true } }
            AnimatedVisibility(
                visibleState = visible,
                enter = if (reducedMotion) EnterTransition.None else fadeIn(tween(CHIP_MILLIS)) + scaleIn(tween(CHIP_MILLIS), initialScale = 0.6f) + expandHorizontally(tween(CHIP_MILLIS)),
            ) {
                ReactionChip(
                    chip = chip,
                    label = labels[index],
                    onToggle = { onToggle(chip.emoji) },
                    onShowReactors = onShowReactors?.let { show -> { show(chip.emoji) } },
                )
            }
        }
        if (moreLabel != null) {
            OverflowChip(hidden = row.hidden, label = moreLabel, onShowReactors = onShowReactors?.let { show -> { show(null) } })
        }
    }
}

@Composable
private fun reactionLabel(chip: ReactionChipUi): String {
    val people = if (chip.own) {
        pluralStringResource(R.plurals.reaction_chip_people_own, chip.count, chip.count)
    } else {
        pluralStringResource(R.plurals.reaction_chip_people, chip.count, chip.count)
    }
    return stringResource(R.string.reaction_chip_label, chip.emoji, people)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReactionChip(chip: ReactionChipUi, label: String, onToggle: () -> Unit, onShowReactors: (() -> Unit)?) {
    val clickLabel = if (chip.own) stringResource(R.string.message_react_remove) else stringResource(R.string.message_react_with, chip.emoji)
    val longClickLabel = onShowReactors?.let { stringResource(R.string.message_reactors_action) }
    ChipSlot(
        modifier = Modifier
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = clickLabel,
                onLongClickLabel = longClickLabel,
                role = Role.Button,
                onClick = onToggle,
                onLongClick = onShowReactors,
            )
            .semantics(mergeDescendants = true) {
                selected = chip.own
                contentDescription = label
            },
    ) {
        ChipFace { textColor ->
            Text(text = chip.emoji, style = MaterialTheme.typography.bodyMedium.copy(fontSize = EMOJI_SIZE), maxLines = 1, overflow = TextOverflow.Clip)
            if (chip.count > 1) {
                Text(text = chip.count.toString(), style = MaterialTheme.typography.labelSmall, color = textColor)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OverflowChip(hidden: Int, label: String, onShowReactors: (() -> Unit)?) {
    ChipSlot(
        modifier = Modifier
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = onShowReactors != null,
                onClickLabel = onShowReactors?.let { stringResource(R.string.message_reactors_action) },
                role = Role.Button,
                onClick = { onShowReactors?.invoke() },
            )
            .semantics(mergeDescendants = true) { contentDescription = label },
    ) {
        ChipFace { textColor ->
            Text(text = "+$hidden", style = MaterialTheme.typography.labelSmall, color = textColor, maxLines = 1)
        }
    }
}

/**
 * The touch area of a chip: [Dimensions.reactionChipHitHeight] tall, with the chip at its bottom so the
 * area reaches up into the bubble and ends where the reserved space does.
 */
@Composable
private fun ChipSlot(modifier: Modifier, content: @Composable () -> Unit) {
    Box(
        modifier = modifier.height(Dimensions.reactionChipHitHeight).padding(horizontal = Dimensions.messageRowSpacing / 2),
        contentAlignment = Alignment.BottomCenter,
    ) { content() }
}

/** The look of a chip: plain glass, ours included; our own is told apart by its semantics alone. */
@Composable
private fun ChipFace(content: @Composable (textColor: androidx.compose.ui.graphics.Color) -> Unit) {
    Row(
        modifier = Modifier.height(Dimensions.reactionChipHeight).glassFill(RoundedCornerShape(50)).padding(horizontal = Dimensions.reactionChipPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) { content(NyxTheme.colors.content) }
}

private val EMOJI_SIZE = 12.sp
private const val HANG_MILLIS = 150
private const val CHIP_MILLIS = 150
