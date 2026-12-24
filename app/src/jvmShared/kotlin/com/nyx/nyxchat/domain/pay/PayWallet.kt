package com.nyx.nyxchat.domain.pay

/**
 * A token held for [did]. [retried] says it was already reserved for that DID before this call, so an
 * earlier `fund` with it may have reached the mediator and only the answer been lost.
 */
class Reserved(val id: Long, val did: String, val bytes: ByteArray, val retried: Boolean) {
    override fun toString(): String = "Reserved(retried=$retried)"
}

class PendingBatch(val state: ByteArray, val request: ByteArray) {
    override fun toString(): String = "PendingBatch()"
}

/** A DID this device marked for an epoch, the kind of the mark, and the mailbox whose link carried it; [INVITE] for an open invite of ours. */
class FundedMark(val did: String, val kind: MarkKind, val via: String? = null) {
    override fun toString(): String = "FundedMark(kind=$kind)"

    companion object {
        /** Stands for a mailbox in [via] on the mark of an invite: it went out on the main socket, and no renewal takes it over. */
        const val INVITE = "invite"
    }
}

/** The subscription wallet in the encrypted database. */
interface PayWallet {
    suspend fun hasAnyTokens(): Boolean

    suspend fun tokenCount(epoch: String): Int

    /**
     * A token of [epoch] for each of [dids], in order, written down as theirs before anything is sent:
     * the one already reserved for that DID and kind, or else the next unreserved one. A DID with
     * neither is left out, and the ones after it still get theirs.
     */
    suspend fun reserve(epoch: String, kind: MarkKind, dids: List<String>): List<Reserved>

    /** Marks [did] for [epoch] and ends the reservation of [token] in one step: the token is gone when [spent], free again when not. */
    suspend fun settleFund(token: Long, did: String, kind: MarkKind, epoch: String, spent: Boolean, via: String?)

    /** The token is dead (the mediator took it as spent or invalid), whoever spent it. */
    suspend fun spend(token: Long)

    /** The token goes back to the unreserved ones. */
    suspend fun release(token: Long)

    suspend fun pending(epoch: String): PendingBatch?

    suspend fun savePending(epoch: String, batch: PendingBatch, requestDigest: ByteArray)

    suspend fun dropPending(epoch: String)

    /** Stores [tokens] for [epoch] and clears its pending batch in one step. */
    suspend fun settleIssue(epoch: String, tokens: List<ByteArray>)

    /** How many tokens of [epoch] are neither spent nor reserved for a DID. */
    suspend fun freeCount(epoch: String): Int

    /** Takes up to [count] free tokens of [epoch] out of the wallet, for another device of the account. */
    suspend fun takeFree(epoch: String, count: Int): List<ByteArray>

    /** Adds [tokens] another device of the account gave for [epoch]; one this wallet already holds is not added twice. */
    suspend fun addTokens(epoch: String, tokens: List<ByteArray>)

    suspend fun isFunded(did: String, kind: MarkKind, epoch: String): Boolean

    suspend fun recordFunded(did: String, kind: MarkKind, epoch: String)

    /** A chat moved to the mailbox [via], or to the main socket when [via] is null: the marks on [peer] renew there from now on, and those on [oldOwn] are dropped with it. */
    suspend fun moveMarks(peer: String, oldOwn: String, via: String?)

    /** The invite of [did] became a chat: its marks are like those of any chat on the main socket. */
    suspend fun keepInviteMark(did: String)

    /** Forgets the marks on [dids], and the waits for a token of their chats: nothing renews them any more. */
    suspend fun forgetMarks(dids: Collection<String>)

    /** Forgets the marks that went out on the link of [mailbox], and the one on [mailbox] itself. */
    suspend fun forgetMarksVia(mailbox: String)

    /** The marks this device put on DIDs for [epoch]. */
    suspend fun funded(epoch: String): List<FundedMark>

    /** The peers of the chats that wait for a token. */
    suspend fun parkedChats(): Set<String>

    suspend fun setParked(did: String, parked: Boolean)

    /** Forgets every token and mark of an epoch before [epoch]. */
    suspend fun dropBefore(epoch: String)
}
