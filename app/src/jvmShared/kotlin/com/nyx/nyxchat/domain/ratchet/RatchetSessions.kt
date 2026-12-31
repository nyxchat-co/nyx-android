package com.nyx.nyxchat.domain.ratchet

/**
 * What the connection lifecycle asks of the pairwise Olm ratchet:
 * take an `init`, send what waited for a session once there is one, and tell every peer that this
 * device was restored. The sessions themselves live in `data/ratchet`.
 */
interface RatchetSessions {

    /**
     * Applies the `init` in [message], a handler document of type `navia-ratchet/1.0/init`; any
     * other message is ignored. Returns once the sessions are replaced, so the frames behind it are
     * read with the new session.
     */
    suspend fun handleInit(message: String)

    /**
     * Sends what waited for a session, first for every session that already exists and then each
     * time one becomes ready, for as long as the connection holds: the direct and whistle messages
     * of the pair, the group copies marked `AWAITING_SESSION`, a first frame to the sender of an
     * accepted `init` (so it has a session even when nothing else is queued for it), and, after an
     * `init` that says the peer lost messages, the ones it may have lost. What a session owes is in
     * the database, so a session made while no collector ran, or whose flush failed or was cut off
     * by a kill, is served by the first pass. [onSessionReady] runs after each, for the group and the chat-timer
     * outboxes, whose frames wait in their queues for a session the same way. Never returns except
     * by cancellation. A session of a held mailbox is [serveHeldSessions]'s.
     */
    suspend fun flushUntilCancelled(onSessionReady: suspend (session: Pair<String, String>?) -> Unit)

    /**
     * Sends what each session that becomes ready on a held mailbox owes, on that mailbox's link while it is up, for as long as the
     * account is open: a mailbox hears a session whether or not the main socket is connected, and an account whose DIDs are all
     * mailboxes has no main socket. [onSessionReady] runs after each. Never returns except by cancellation.
     */
    suspend fun serveHeldSessions(onSessionReady: suspend (session: Pair<String, String>) -> Unit)

    /**
     * Sends what the sessions of [ourDid] owe and what waits for them, as [flushUntilCancelled] does
     * for every account while the main socket is up: for a whistle account, whose frames leave on a
     * link of its own, it runs when that link authenticates, so the first frame of a session and a
     * resend leave whatever the main socket is doing. A resend that the last one is too close to stays
     * owed for the next pass. Never throws except to propagate cancellation.
     */
    suspend fun serveAccount(ourDid: String)

    /**
     * Sends an `init {restored}` to every direct peer and group member this device has no session
     * with, which is what a restore leaves it with: the conversation tables come back from the
     * backup and the sessions do not. A pair asked within the last ten minutes is left alone, so a
     * reconnect does not repeat it. Best effort: a peer that is not reachable is asked again at the
     * next connect. The `init` names the newest message the restored archive held as `have_until`.
     */
    suspend fun announceRestored(ourDid: String? = null)
}
