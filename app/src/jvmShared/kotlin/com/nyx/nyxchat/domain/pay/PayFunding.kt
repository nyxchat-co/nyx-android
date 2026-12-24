package com.nyx.nyxchat.domain.pay

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Who of the DIDs asked for a mark got one, who had no token to pay with, and who could not be reached.
 * [ownStands] says the own DID asked for beside them holds its mark (true when none was asked for); [ownNoToken] says it is missing for want of a token.
 */
class FundResult(
    val funded: Set<String>,
    val noToken: Set<String>,
    val failed: Set<String>,
    val ownStands: Boolean = true,
    val ownNoToken: Boolean = false,
) {
    override fun toString(): String = "FundResult(funded=${funded.size}, noToken=${noToken.size}, failed=${failed.size})"

    companion object {
        fun allWithoutToken(dids: Collection<String>, ownDid: String? = null) = FundResult(emptySet(), dids.toSet(), emptySet(), ownStands = ownDid == null, ownNoToken = ownDid != null)
    }
}

/** The mediator asked for a subscription and no token paid for it: "One of you needs a subscription". */
class PaymentRequiredException : Exception("payment_required")

/** An invite of ours that can still be answered: its DID, the last instant somebody may write to it and when it was made, in epoch millis. */
class OpenInvite(val did: String, val until: Long, val made: Long = 0) {
    override fun toString(): String = "OpenInvite()"
}

/** What the send paths use of the payment engine when the mediator answers `payment_required`. */
interface PayFunding {
    /**
     * Spends one token on each of [dids] for [kind], and on [ownDid] as well when it carries no mark
     * yet, so that the peer can answer. A DID left without a token is parked: [group] says whether it
     * belongs to a group, which retries on the next inbound group frame, or to a chat, which retries
     * when its peer writes.
     */
    suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult

    /**
     * Puts an `in` mark on the DID of each of [invites], oldest first, so that a free account can answer them, for every
     * month they are open in. Costs one token for a DID and month, none for one that is marked, and leaves the last quarter
     * of the month's tokens to the chats. In the hours after a batch only the one made just now is marked: a person may be
     * showing it, and the others wait with the chats ([PayEngine.markChats]). No failure is told: the next call tries again. No renewal takes these marks over
     * until [keepInviteMark] says the invite became a chat.
     */
    suspend fun fundInvites(invites: List<OpenInvite>) = Unit

    /** The invite of [did] became a chat: its mark renews with the others from now on. */
    suspend fun keepInviteMark(did: String) = Unit

    /** Renews, on the link of [mailbox] that has just authenticated, the marks that went out on it; see [PayEngine.renewVia]. */
    suspend fun renewVia(mailbox: String)

    /** A chat moved to the mailbox [via], or to the main socket when it is null; see [PayWallet.moveMarks]. */
    suspend fun moveMarks(peer: String, oldOwn: String, via: String?)

    /** The chat or group member of [dids] is gone (a chat deleted, a group left, a member removed): their marks are forgotten, so nothing renews them. */
    suspend fun forget(dids: Collection<String>) = Unit

    /** The mailbox is closed: the marks that went out on its link are forgotten with it. */
    suspend fun forgetMailbox(mailbox: String) = Unit

    companion object {
        /** A build or a test without the engine: nobody has a token. */
        val None = object : PayFunding {
            override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean) = FundResult.allWithoutToken(dids, ownDid)

            override suspend fun renewVia(mailbox: String) = Unit

            override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) = Unit
        }
    }
}

/** The engine behind the send paths, built on the first fund, so nothing that sends reaches the database before the PIN. */
@Singleton
class DeferredPayFunding @Inject constructor(private val engine: dagger.Lazy<PayEngine>) : PayFunding {
    override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean) = engine.get().fund(dids, kind, ownDid, group)

    override suspend fun fundInvites(invites: List<OpenInvite>) = engine.get().fundInvites(invites)

    override suspend fun keepInviteMark(did: String) = engine.get().keepInviteMark(did)

    override suspend fun renewVia(mailbox: String) = engine.get().renewVia(mailbox)

    override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) = engine.get().moveMarks(peer, oldOwn, via)

    override suspend fun forget(dids: Collection<String>) = engine.get().forget(dids)

    override suspend fun forgetMailbox(mailbox: String) = engine.get().forgetMailbox(mailbox)
}
