package com.nyx.nyxchat.domain.control

/**
 * The revisions that are stamped from a clock: a chat's synced state, the level and name, a profile name or picture. One is
 * taken only up to [MAX_AHEAD_MS] past our clock, which leaves room for a device whose clock is far off, and stops a single
 * huge one from outranking every later change.
 */
object Revisions {
    const val MAX_AHEAD_MS = 366L * 24 * 60 * 60 * 1000

    fun isSound(rev: Long, nowMs: Long): Boolean = rev <= nowMs + MAX_AHEAD_MS

    /** [stored] as far as it counts: one stored past the ceiling counts as none, so the next change replaces it. */
    fun held(stored: Long, nowMs: Long): Long = if (isSound(stored, nowMs)) stored else 0
}
