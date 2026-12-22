package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.model.MessageReaction

/**
 * One chip of the strip under a bubble: an emoji, how many people hold it and whether one of them
 * is us, which highlights it and makes a tap take it back.
 */
@Immutable
internal data class ReactionChipUi(val emoji: String, val count: Int, val own: Boolean)

/**
 * The reactions under one bubble, most held first. [ownEmoji] is the one we hold, if any: a person
 * holds at most one reaction to a message.
 */
@Immutable
internal data class ReactionStripUi(val chips: List<ReactionChipUi>) {
    val ownEmoji: String? get() = chips.firstOrNull { it.own }?.emoji
}

/**
 * The strip of every message in [reactions], by message id. A chip counts the reactors of its emoji
 * and is [ReactionChipUi.own] when [ownDid] is one of them; the chips run from the most held emoji
 * to the least, and among equals in the order they were first used. A message without a reaction
 * has no entry.
 */
internal fun reactionStripsOf(reactions: List<MessageReaction>, ownDid: String?): Map<String, ReactionStripUi> = reactions
    .groupBy { it.messageId }
    .mapValues { (_, held) ->
        val chips = held.groupBy { it.emoji }
            .map { (emoji, reactors) ->
                Triple(ReactionChipUi(emoji, reactors.size, own = ownDid != null && reactors.any { it.reactorDid == ownDid }), reactors.minOf { it.at }, emoji)
            }
            .sortedWith(compareByDescending<Triple<ReactionChipUi, Long, String>> { it.first.count }.thenBy { it.second })
            .map { it.first }
        ReactionStripUi(chips)
    }

/** The reactions on [messageId], in the order they were made: who holds which emoji, for the sheet that names them. */
internal fun reactorsOf(reactions: List<MessageReaction>, messageId: String): List<MessageReaction> = reactions.filter { it.messageId == messageId }.sortedBy { it.at }

/** What the strip draws: the chips that fit, and how many more distinct emoji are folded into "+N". */
@Immutable
internal data class ReactionRow(val shown: List<ReactionChipUi>, val hidden: Int)

/** Most chips a row shows before the rest go into "+N". */
internal const val MAX_REACTION_CHIPS = 3

// Widths in dp, estimated from the chip layout (6 dp padding, 12 sp emoji, 4 dp gap), so the choice
// below is a pure function of the chips and the room, the same on both platforms.
private const val CHIP_WIDTH = 27f
private const val COUNT_GAP = 4f
private const val DIGIT_WIDTH = 7f
private const val OVERFLOW_BASE = 12f
private const val CHIP_GAP = 4f

internal fun reactionChipWidth(chip: ReactionChipUi): Float = if (chip.count > 1) CHIP_WIDTH + COUNT_GAP + chip.count.toString().length * DIGIT_WIDTH else CHIP_WIDTH

internal fun reactionOverflowWidth(hidden: Int): Float = OVERFLOW_BASE + DIGIT_WIDTH * (1 + hidden.toString().length)

/**
 * The chips to draw from [chips] (most held first) in [room] dp: at most [MAX_REACTION_CHIPS], then a
 * "+N" for the distinct emoji left out. Our own reaction is always drawn: when it is not among the
 * top ones it takes the last place, and the row keeps the order of [chips]. When the row and its
 * "+N" would be wider than [room], chips move into the "+N" one by one, down to a single chip.
 */
internal fun reactionRowOf(chips: List<ReactionChipUi>, room: Float): ReactionRow {
    if (chips.isEmpty()) return ReactionRow(emptyList(), 0)
    for (count in minOf(chips.size, MAX_REACTION_CHIPS) downTo 2) {
        val row = reactionRowOfTop(chips, count)
        if (reactionRowWidth(row) <= room) return row
    }
    return reactionRowOfTop(chips, 1)
}

private fun reactionRowOfTop(chips: List<ReactionChipUi>, count: Int): ReactionRow {
    val top = chips.take(count)
    val own = chips.firstOrNull { it.own }
    val shown = if (own == null || own in top) top else chips.filter { it == own || it in top.dropLast(1) }
    return ReactionRow(shown, chips.size - count)
}

private fun reactionRowWidth(row: ReactionRow): Float {
    val parts = row.shown.map(::reactionChipWidth) + if (row.hidden > 0) listOf(reactionOverflowWidth(row.hidden)) else emptyList()
    return parts.sum() + (parts.size - 1) * CHIP_GAP
}
