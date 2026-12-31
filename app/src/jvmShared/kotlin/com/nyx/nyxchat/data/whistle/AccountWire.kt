package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.websocket.model.AckResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place that decides which socket an account that is not the main one speaks on: a whistle
 * DID goes to [WhistleLinks], a mailbox DID to [MailboxLinks], and [carries] says whether a DID is
 * either. The data layer asks this and nothing else, so a mailbox DID can reach the main socket by
 * no path that skips the question.
 */
@Singleton
class AccountWire @Inject internal constructor(
    private val navia: NaviaManager,
    private val whistles: WhistleLinks,
    private val mailboxes: MailboxLinks,
) : WhistleWire {

    /** Asks Navia's durable registry, so a mailbox whose row is gone still reaches its own link and never the whistle one. */
    private suspend fun wireOf(did: String): WhistleWire {
        val mailbox = try {
            navia.isMailboxDidIfOpen(did)
        } catch (e: NaviaClosedException) {
            navia.isKnownMailboxDid(did)
        }
        return if (mailbox) mailboxes else whistles
    }

    /**
     * For a call that cannot suspend: the verdict already asked for in this process. A DID neither verdict is cached for gets no wire,
     * so a mailbox DID never reaches [WhistleLinks] on a miss.
     */
    private fun cachedWireOf(did: String): WhistleWire? = when {
        navia.isKnownMailboxDid(did) -> mailboxes
        navia.isKnownWhistleDid(did) -> whistles
        else -> null
    }

    override suspend fun carries(did: String): Boolean = navia.isOffMainDidIfOpen(did)

    override fun isUp(whistleDid: String): Boolean = cachedWireOf(whistleDid)?.isUp(whistleDid) ?: false

    override fun wake(whistleDid: String) {
        cachedWireOf(whistleDid)?.wake(whistleDid)
    }

    override suspend fun send(whistleDid: String, to: String, envelope: String, openNavia: Boolean, dial: Boolean): AckResult = wireOf(whistleDid).send(whistleDid, to, envelope, openNavia, dial)

    override suspend fun sendUnconfirmed(whistleDid: String, to: String, envelope: String, openNavia: Boolean): Boolean = wireOf(whistleDid).sendUnconfirmed(whistleDid, to, envelope, openNavia)

    override fun holdFor(whistleDid: String, millis: Long) {
        cachedWireOf(whistleDid)?.holdFor(whistleDid, millis)
    }

    override fun wakeAfter(whistleDid: String, millis: Long) {
        cachedWireOf(whistleDid)?.wakeAfter(whistleDid, millis)
    }

    override fun retire(whistleDid: String) {
        cachedWireOf(whistleDid)?.retire(whistleDid)
    }
}
