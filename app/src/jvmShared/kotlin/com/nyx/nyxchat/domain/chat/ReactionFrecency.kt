package com.nyx.nyxchat.domain.chat

import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow

/**
 * How much an emoji has been used as a reaction: [score] as it stood at [at] (epoch milliseconds),
 * decayed from there by [ReactionFrecency].
 */
data class EmojiUse(val emoji: String, val score: Double, val at: Long) {
    // The history of what a person reacts with
    override fun toString(): String = "EmojiUse(redacted)"
}

/** Where the counts are kept, on this device only. */
interface ReactionUsageStore {
    fun load(): List<EmojiUse>

    fun save(uses: List<EmojiUse>)
}

/**
 * Frecency of the reaction emoji: every use adds 1, and what was counted before halves each
 * [HALF_LIFE_MS]. It picks the six emoji of the quick bar and the recent row of the full picker.
 */
object ReactionFrecency {

    const val HALF_LIFE_MS = 14L * 24 * 60 * 60 * 1000
    const val MAX_ENTRIES = 50
    const val BAR_SLOTS = 6
    const val RECENT_LIMIT = 24

    private val byRank = compareByDescending<Pair<EmojiUse, Double>> { it.second }.thenByDescending { it.first.at }

    fun scoreAt(use: EmojiUse, now: Long): Double = use.score * 0.5.pow(maxOf(0L, now - use.at).toDouble() / HALF_LIFE_MS)

    /** [uses] with one more use of [emoji] at [now], the lowest scores dropped past [MAX_ENTRIES]. */
    fun record(uses: List<EmojiUse>, emoji: String, now: Long): List<EmojiUse> {
        val previous = uses.firstOrNull { it.emoji == emoji }?.let { scoreAt(it, now) } ?: 0.0
        val next = uses.filter { it.emoji != emoji } + EmojiUse(emoji, previous + 1.0, now)
        return next.map { it to scoreAt(it, now) }.sortedWith(byRank).take(MAX_ENTRIES).map { it.first }
    }

    /** The emoji of [uses], the most used first. */
    fun ranked(uses: List<EmojiUse>, now: Long): List<String> = uses.map { it to scoreAt(it, now) }.sortedWith(byRank).map { it.first.emoji }

    /**
     * The [BAR_SLOTS] emoji of the quick bar: the ranked ones, then [defaults] in their order for
     * the slots the history does not fill.
     */
    fun slots(uses: List<EmojiUse>, now: Long, defaults: List<String> = ReactionRules.QUICK_EMOJI): List<String> = (ranked(uses, now) + defaults).distinct().take(BAR_SLOTS)
}

/** The reaction counts of this device: what a send adds to them, and what the bar and the picker read from them. */
@Singleton
class ReactionUsage @Inject constructor(private val store: ReactionUsageStore) {

    fun record(emoji: String, now: Long = System.currentTimeMillis()) {
        synchronized(this) { store.save(ReactionFrecency.record(store.load(), emoji, now)) }
    }

    fun slots(now: Long = System.currentTimeMillis()): List<String> = ReactionFrecency.slots(store.load(), now)

    fun recent(now: Long = System.currentTimeMillis()): List<String> = ReactionFrecency.ranked(store.load(), now)
}
