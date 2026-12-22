package com.nyx.nyxchat.domain.model

/**
 * What one fan-out of a group control frame did: the `group-members` roster or our `group-leave`.
 *
 * @property sent recipients whose frame was ACKed by the mediator on this attempt
 * @property queued recipients still waiting in the outbox. The next authenticated connection
 *   replays them.
 */
data class GroupFanOutResult(
    val sent: Int,
    val queued: Int,
) {
    /** True once no recipient is left waiting for this frame. */
    val isComplete: Boolean get() = queued == 0
}
