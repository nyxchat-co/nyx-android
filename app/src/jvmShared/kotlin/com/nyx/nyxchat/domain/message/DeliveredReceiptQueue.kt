package com.nyx.nyxchat.domain.message

/**
 * Where the handlers of stored messages put the `delivered` receipts they owe (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 * A receipt never travels alone: the queue holds it until the user's next frame to that sender
 * leaves ([releaseBehind]) and sends every id owed to that sender of that conversation right behind
 * it, so the mediator never sees a frame whose only reason is that a message arrived
 * (`DeliveredReceiptBatcher`). A whistle thread is the exception: its receipt goes after a short random hold.
 */
interface DeliveredReceiptQueue {

    /**
     * Owes [id] to [senderDid] in [conversationId]. Returns at once; the frame goes out behind the
     * user's next frame to that sender ([releaseBehind]), or, in a whistle thread, when its hold ends.
     * An id already owed is not owed twice.
     */
    fun enqueue(conversationId: String, senderDid: String, id: String)

    /**
     * The user's frame to [peerDid] in [conversationId] has just been taken by the mediator: sends
     * the receipts owed to that peer right behind it. Returns at once.
     */
    fun releaseBehind(conversationId: String, peerDid: String)

    /**
     * Sends every receipt whose hold is running, a whistle thread's, without waiting for it, and
     * returns once the attempts are made. Best-effort like the receipt itself: a receipt that cannot
     * be sent is dropped, and only the caller's cancellation propagates. Receipts waiting for a frame
     * of the user stay.
     */
    suspend fun flushNow()

    companion object {
        /** A queue that holds nothing. */
        val None: DeliveredReceiptQueue = object : DeliveredReceiptQueue {
            override fun enqueue(conversationId: String, senderDid: String, id: String) = Unit

            override fun releaseBehind(conversationId: String, peerDid: String) = Unit

            override suspend fun flushNow() = Unit
        }
    }
}
