package com.nyx.nyxchat.domain.gcall

/**
 * What one reconcile of our ring key in a group does (`docs/protocols/group-calls.md`, "Ring wake"), as a value over what the
 * database holds. The iOS app has the same plan.
 *
 * - A group of more than [GroupCallRules.RING_MAX_MEMBERS] members rings nobody, so nothing changes until it is small again.
 * - Without a key one is made.
 * - A DID that was sent our key and is no longer among the recipients of a `gcall-start` makes a new one with a higher [n], so
 *   the key it holds rings nobody: every recipient is owed the new one and our DID is advertised again. One that only moved to
 *   another DID is the same member, and the key stays.
 * - The rows of DIDs that are no recipients any more are deleted.
 * - Every recipient not yet sent the key of [n] is queued it.
 */
class GroupRingKeyPlan private constructor(
    /** The key to write into our row, or null while the one there stays. */
    val renewed: ByteArray?,
    val n: Long,
    val delete: List<String>,
    val queue: List<String>,
) {
    companion object {
        /**
         * @param held whether we have a key now; [ownN] is the `n` of the last one, 0 before the first
         * @param sent the `n` of our key each other DID with a row was sent, null when it was sent none
         * @param moved the DIDs in [sent] that a recipient had before
         * @param members how many the group has, ourselves included
         */
        fun of(held: Boolean, ownN: Long, sent: Map<String, Long?>, recipients: List<String>, moved: Set<String>, members: Int, now: Long, newKey: () -> ByteArray): GroupRingKeyPlan {
            if (members > GroupCallRules.RING_MAX_MEMBERS) return GroupRingKeyPlan(renewed = null, ownN, delete = emptyList(), queue = emptyList())
            val gone = sent.keys - recipients.toSet()
            val renewed = if (!held || (gone - moved).any { sent[it] != null }) newKey() else null
            val n = if (renewed != null) maxOf(now, ownN + 1) else ownN
            return GroupRingKeyPlan(renewed, n, gone.sorted(), queue = recipients.filter { renewed != null || sent[it] != n })
        }
    }
}
