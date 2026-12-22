package com.nyx.nyxchat.data.prekey

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** What a [InviteSlotDirectory] call came to. */
sealed interface SlotResult<out T> {
    data class Ok<out T>(val value: T) : SlotResult<T>

    /** The mediator holds no such slot: it was taken, dropped or expired, or never existed. All the same answer. */
    data object Gone : SlotResult<Nothing>

    /** Over a limit; the same request may pass after [retryAfterS] seconds, when the mediator said. */
    data class RateLimited(val retryAfterS: Long?) : SlotResult<Nothing>

    /** No retry will help when [permanent]: the mediator does not serve `slot/1` or refused the request. Otherwise the same request can be made again later. */
    data class Failed(val permanent: Boolean) : SlotResult<Nothing>
}

/**
 * The mediator's one-time slots for word codes: the owner puts the sealed invite of a code for the 24 hours of its
 * life, the requester takes it once, and a refresh drops it. Each call goes on the link of the DID it names when that
 * is a mailbox, so a mailbox invite's slot never reaches the main socket.
 */
interface InviteSlotDirectory {
    /** Whether the main connection's session lists `slot/1`. With mailboxes the answer comes from the mailbox's own link, at the put. */
    fun listed(): Boolean

    /**
     * Stores [blob] under [id] for [ttlMs], from [did]. An [open] slot is read by anyone with [get], as often as they ask, and
     * is never taken.
     */
    suspend fun put(did: String, id: String, blob: String, open: Boolean, ttlMs: Long): SlotResult<Unit>

    /** Reads the blob of the open slot [id], from our own DID [via]. A slot that is not open, or is gone, is [SlotResult.Gone]. */
    suspend fun get(id: String, via: String): SlotResult<String>

    /**
     * Takes the blob of [id] with [claim], from our own DID [via]. The same claim asks again after a lost answer and gets the
     * blob again; any other claim gets [SlotResult.Gone].
     */
    suspend fun take(id: String, claim: ByteArray, via: String): SlotResult<String>

    /** Deletes [id] of [did]. A slot that is already gone counts as deleted: the result is [SlotResult.Ok] for both answers. */
    suspend fun drop(did: String, id: String): SlotResult<Unit>
}

/** [InviteSlotDirectory] over the control client; it sends nothing on a connection whose session lacks `slot/1`. */
@Singleton
class MediatorInviteSlots @Inject constructor(
    private val controlClient: MediatorControlClient,
    private val mailboxes: MailboxLinks,
    private val mailboxDids: MailboxDids,
) : InviteSlotDirectory {

    override fun listed(): Boolean = controlClient.lists(MediatorFeature.SLOT)

    override suspend fun put(did: String, id: String, blob: String, open: Boolean, ttlMs: Long): SlotResult<Unit> {
        val members = SlotCodec.putMembers(id, blob, ttlMs / 1_000, open) ?: return SlotResult.Failed(permanent = true)
        return read(attempt("put") { request(did, SlotCodec.TYPE_PUT, members) }, goneIs = SlotResult.Failed(permanent = true)) { body ->
            if (SlotCodec.isReplyFor(body, id)) Unit else null
        }
    }

    override suspend fun take(id: String, claim: ByteArray, via: String): SlotResult<String> {
        val members = SlotCodec.takeMembers(id, claim) ?: return SlotResult.Failed(permanent = true)
        return read(attempt("take") { request(via, SlotCodec.TYPE_TAKE, members) }, goneIs = SlotResult.Gone) { body -> SlotCodec.blobOf(body, id) }
    }

    override suspend fun get(id: String, via: String): SlotResult<String> {
        val members = SlotCodec.getMembers(id) ?: return SlotResult.Failed(permanent = true)
        return read(attempt("get") { request(via, SlotCodec.TYPE_GET, members) }, goneIs = SlotResult.Gone) { body -> SlotCodec.blobOf(body, id) }
    }

    override suspend fun drop(did: String, id: String): SlotResult<Unit> {
        val members = SlotCodec.dropMembers(id) ?: return SlotResult.Failed(permanent = true)
        return read(attempt("drop") { request(did, SlotCodec.TYPE_DROP, members) }, goneIs = SlotResult.Ok(Unit)) { body ->
            if (SlotCodec.isReplyFor(body, id)) Unit else null
        }
    }

    /** On the link of [from] when it is a mailbox, so a mailbox DID never reaches the main socket; otherwise on the main connection. */
    private suspend fun request(from: String, type: String, members: JSONObject): ControlResult = if (mailboxDids.isMailboxOrUnknown(from)) {
        mailboxes.request(from, type, FEATURE, members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
    } else {
        controlClient.request(type, FEATURE, members)
    }

    private fun <T : Any> read(result: ControlResult, goneIs: SlotResult<T>, value: (String) -> T?): SlotResult<T> = when (result) {
        is ControlResult.Replied -> {
            val read = if (result.type == SlotCodec.TYPE_SLOT) value(result.body) else null
            if (read != null) SlotResult.Ok(read) else SlotResult.Failed(permanent = true)
        }
        // A bare ACK is a mediator that does not serve the type
        ControlResult.Acked -> SlotResult.Failed(permanent = true)
        is ControlResult.Nacked -> when (result.code) {
            NackCode.GONE -> goneIs
            NackCode.RATE_LIMITED -> SlotResult.RateLimited(result.retryAfterSeconds)
            else -> SlotResult.Failed(permanent = result.code !in TRANSIENT_CODES)
        }
        is ControlResult.NotSent -> SlotResult.Failed(
            permanent = result.reason == ControlResult.NotSent.Reason.FEATURE_NOT_LISTED || result.reason == ControlResult.NotSent.Reason.NO_SESSION,
        )
        ControlResult.TimedOut, ControlResult.ConnectionLost -> SlotResult.Failed(permanent = false)
    }

    /** One request, asked again once with a fresh id and the same members (so the same claim) when no answer came. A lost connection is not retried: the retry would find none. */
    private suspend fun attempt(what: String, send: suspend () -> ControlResult): ControlResult {
        val result = send().let { if (it == ControlResult.TimedOut) send() else it }
        Logger.d(TAG, "slot $what: $result")
        return result
    }

    private companion object {
        const val TAG = "InviteSlots"
        val FEATURE = setOf(MediatorFeature.SLOT)
        val TRANSIENT_CODES = setOf(NackCode.UNAVAILABLE, NackCode.STALE_SESSION, NackCode.REPLAYED)
    }
}
