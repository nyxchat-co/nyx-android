package com.nyx.nyxchat.data.sync

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a link-up of a mailbox answers, by its DID: a dial of the sweep, which alone carries a report of this device's keys, or the
 * opening of its chat, on which as on the sweep's a new mailbox may write first. Each mark is set at the dial and used once, so a link
 * dialled again after its socket closed has none, and neither has one that a wake had dialled.
 */
@Singleton
class PairDials @Inject constructor() {
    private val bySweep = ConcurrentHashMap.newKeySet<String>()
    private val forPerson = ConcurrentHashMap.newKeySet<String>()
    private val byOpening = ConcurrentHashMap.newKeySet<String>()

    /** The person opened the chat of [did] while its link was down. */
    fun opening(did: String) {
        byOpening.add(did)
    }

    /** The chat of [did] left the screen, or the dial its opening made did not come up: no later link-up is that dial's. */
    fun closed(did: String) {
        byOpening.remove(did)
    }

    /** Whether the link-up of [did] that just came is the one the opening of its chat dialled; the mark is used up. */
    fun opened(did: String): Boolean = byOpening.remove(did)

    /** The session ends: every link it dialled goes with it. */
    fun forget() {
        bySweep.clear()
        forPerson.clear()
        byOpening.clear()
    }

    fun sweeping(did: String) {
        bySweep.add(did)
    }

    /** The dial of the sweep did not come up: nothing later answers it. */
    fun sweepFailed(did: String) {
        bySweep.remove(did)
    }

    /** The person had the link of [did] dialled: its next link-up is theirs, whoever else asked for it. */
    fun forPerson(did: String) {
        forPerson.add(did)
    }

    /** Whether the link-up of [did] that just came answers the sweep and nobody else; both marks are used up. */
    fun take(did: String): Boolean {
        val person = forPerson.remove(did)
        return bySweep.remove(did) && !person
    }
}
