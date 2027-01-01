package com.nyx.nyxchat.domain.gcall

/**
 * What one reconcile of our ring key in a group does (`docs/protocols/group-calls.md`, "Ring wake"), as a value over what the
 * database holds. The iOS app has the same plan.
 *
 * - A group of more than [GroupCallRules.RING_MAX_MEMBERS] members rings nobody, so nothing changes until it is small again.
 * - Without a key one is made. A new key's [n] is the hour it is made in, or one above the last, so that members of two of our
 *   groups learn nothing finer of when we made theirs. The first one here goes a day past the hour and one: a restore starts our
 *   numbers anew, and members may hold a raised one.
 * - A DID that was sent our key and is no longer among the recipients of a `gcall-start` makes a new one with a higher [n], so
 *   the key it holds rings nobody: every recipient is owed the new one and our DID is advertised again. One that only moved to
 *   another DID is the same member, and the key stays.
 * - With a raise the key stays and [n] goes a day past the hour: a member may hold the key of a linked device of ours under our
 *   root, and keeps the higher `n`.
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
        private const val HOUR_MS = 60L * 60 * 1000

        /**
         * @param held whether we have a key now; [ownN] is the `n` of the last one, 0 before the first
         * @param sent the `n` of our key each other DID with a row was sent, null when it was sent none
         * @param moved the DIDs in [sent] that a recipient had before
         * @param members how many the group has, ourselves included
         * @param raise whether [n] is to be raised now
         */
        fun of(
            held: Boolean,
            ownN: Long,
            sent: Map<String, Long?>,
            recipients: List<String>,
            moved: Set<String>,
            members: Int,
            now: Long,
            raise: Boolean = false,
            newKey: () -> ByteArray,
        ): GroupRingKeyPlan {
            if (members > GroupCallRules.RING_MAX_MEMBERS) return GroupRingKeyPlan(renewed = null, ownN, delete = emptyList(), queue = emptyList())
            val gone = sent.keys - recipients.toSet()
            val renewed = if (!held || (gone - moved).any { sent[it] != null }) newKey() else null
            val hour = now - now % HOUR_MS
            val n = when {
                renewed != null && ownN == 0L -> hour + GroupCallRules.RING_KEY_MAX_AHEAD_MS + 1
                raise -> maxOf(ownN + 1, hour + GroupCallRules.RING_KEY_MAX_AHEAD_MS)
                renewed != null -> maxOf(ownN + 1, hour)
                else -> ownN
            }
            return GroupRingKeyPlan(renewed, n, gone.sorted(), queue = recipients.filter { renewed != null || sent[it] != n })
        }
    }
}
