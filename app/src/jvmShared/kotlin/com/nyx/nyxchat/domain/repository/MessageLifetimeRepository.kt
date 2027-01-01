package com.nyx.nyxchat.domain.repository

import kotlinx.coroutines.flow.Flow

/** What one [MessageLifetimeRepository.expireDue] pass did. */
data class ExpiryResult(
    /** Messages removed. */
    val expired: Int,
    /** Messages past their time that an item still in transfer holds back until the transfer ends. */
    val heldBack: Int,
)

/** Whether [MessageLifetimeRepository.openViewOnce] let the caller show the message. */
enum class ViewOnceOpen {
    /** This call is the open: the caller shows the item once and then consumes it. */
    OPENED,

    /** The message was opened before, is our own, is not view-once or is gone: nothing is shown. */
    REFUSED,
}

/**
 * What ends a message's life on this device: its disappearing-messages clock and a view-once look
 * (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet", `docs/protocols/attachments.md`). Nothing here sends a frame: a message that expires
 * or is consumed is simply gone on this device, and the other side runs the same clock itself.
 *
 * A whistle thread keeps its device-local setting and is not touched by any of this.
 */
interface MessageLifetimeRepository {

    /**
     * Starts the clock of each copy of our own message, from another device of ours, that was filed with a lifetime and no
     * time: from its send. The sweep then takes those whose time has run out.
     */
    suspend fun startMissingClocks()

    /** The earliest time a message is due to go, or null when no clock runs. Emits again whenever it moves. */
    fun observeNextExpiry(): Flow<Long?>

    /**
     * How many view-once messages hold an item with no use left: opened and not yet closed out, or
     * our own and delivered to the mediator with no copy owed. Emits again as it moves, so a send
     * that settles or an open that was never closed shows up without a poll.
     */
    fun observeViewOnceBacklog(): Flow<Int>

    /**
     * Deletes the items of the view-once messages [observeViewOnceBacklog] counts: what a close
     * that never ran, a kill, or a lock left undone, and our own copy once nothing is owed.
     */
    suspend fun consumeViewOnceBacklog(): Int

    /**
     * Removes every message whose time has run out, with its items, files, reactions and parked
     * ops: a received one leaves a tombstone so a resend after a ratchet reset cannot bring it
     * back, a quote of it loses its snippet, and the unread count is clamped. A message with an item
     * still in transfer waits for the transfer. Also removes the tombstones and parked ops past
     * their own retention.
     */
    suspend fun expireDue(): ExpiryResult

    /**
     * The compare-and-set that lets a received view-once message be shown: [ViewOnceOpen.OPENED] for
     * exactly one caller, once. Called before the item is decrypted, so a second open, from a second
     * screen or after a kill, finds it taken.
     */
    suspend fun openViewOnce(messageId: String): ViewOnceOpen

    /**
     * Deletes the item of a view-once message, its file and its cached picture; the row stays as
     * the "Opened" line. Safe to call again.
     */
    suspend fun consumeViewOnce(messageId: String)
}
