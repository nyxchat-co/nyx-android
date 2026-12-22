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

/** What a [InviteKeyDirectory] call came to. */
sealed interface KeyResult<out T> {
    data class Ok<out T>(val value: T) : KeyResult<T>

    /**
     * No retry will help: the mediator does not serve `prekey/1`, has no such key (it expired), or
     * answered with something that is not a key. A transient failure (no answer, no connection, a
     * limit) is [permanent] false: the same request can be made again later.
     */
    data class Failed(val permanent: Boolean) : KeyResult<Nothing>
}

/**
 * The mediator's key directory for a pending QR or link invite: the inviter stores the ML-KEM key
 * of the code's DID, the scanner fetches it and checks it against the `kh` of the code. A key is
 * kept 26 hours and a fetch does not consume it.
 */
interface InviteKeyDirectory {
    /** Whether the open connection's session lists `prekey/1`. */
    fun listed(): Boolean

    /**
     * Stores [kem] for [did], on the link of [did] when it is a mailbox. Stored only when the mediator answered with the `prekey` frame: a
     * bare ACK comes from a mediator that does not serve `prekey/1` and means the key was not stored.
     */
    suspend fun publish(did: String, kem: ByteArray): KeyResult<Unit>

    /**
     * The 1184-byte key stored for [did]. [via] is our own DID the request is made from: a mailbox
     * sends it on its own link, anything else (or null) on the main connection.
     */
    suspend fun fetch(did: String, via: String? = null): KeyResult<ByteArray>
}

/** [InviteKeyDirectory] over the control client; it sends nothing on a connection whose session lacks `prekey/1`. */
@Singleton
class MediatorInviteKeys @Inject constructor(
    private val controlClient: MediatorControlClient,
    private val mailboxes: MailboxLinks,
    private val mailboxDids: MailboxDids,
) : InviteKeyDirectory {

    override fun listed(): Boolean = controlClient.lists(MediatorFeature.PREKEY)

    override suspend fun publish(did: String, kem: ByteArray): KeyResult<Unit> {
        val members = PrekeyCodec.putMembers(did, kem) ?: return KeyResult.Failed(permanent = true)
        return read(attempt { request(did, PrekeyCodec.TYPE_PUT, members) }) { body ->
            if (PrekeyCodec.isStoredReply(body, did)) Unit else null
        }
    }

    override suspend fun fetch(did: String, via: String?): KeyResult<ByteArray> {
        val members = PrekeyCodec.getMembers(did) ?: return KeyResult.Failed(permanent = true)
        return read(attempt { request(via, PrekeyCodec.TYPE_GET, members) }) { body -> PrekeyCodec.kemOf(body, did) }
    }

    /** On the link of [from] when it is a mailbox, so a mailbox DID never reaches the main socket; otherwise on the main connection. */
    private suspend fun request(from: String?, type: String, members: JSONObject): ControlResult = if (from != null && mailboxDids.isMailboxOrUnknown(from)) {
        mailboxes.request(from, type, FEATURE, members, AppConstants.Mediator.CONTROL_REPLY_TIMEOUT_MS).result
    } else {
        controlClient.request(type, FEATURE, members)
    }

    private fun <T : Any> read(result: ControlResult, value: (String) -> T?): KeyResult<T> = when (result) {
        is ControlResult.Replied -> {
            val read = if (result.type == PrekeyCodec.TYPE_PREKEY) value(result.body) else null
            if (read != null) KeyResult.Ok(read) else KeyResult.Failed(permanent = true)
        }
        // A bare ACK is a mediator that does not serve the type
        ControlResult.Acked -> KeyResult.Failed(permanent = true)
        is ControlResult.Nacked -> KeyResult.Failed(permanent = result.code !in TRANSIENT_CODES)
        is ControlResult.NotSent -> KeyResult.Failed(
            permanent = result.reason == ControlResult.NotSent.Reason.FEATURE_NOT_LISTED || result.reason == ControlResult.NotSent.Reason.NO_SESSION,
        )
        ControlResult.TimedOut, ControlResult.ConnectionLost -> KeyResult.Failed(permanent = false)
    }

    /** One request, asked again once with a fresh id (the control client mints one per call: a get consumes a replay slot) when no answer came. A lost connection is not retried: the retry would find none. */
    private suspend fun attempt(send: suspend () -> ControlResult): ControlResult {
        val result = send().let { if (it == ControlResult.TimedOut) send() else it }
        Logger.d(TAG, "prekey: $result")
        return result
    }

    private companion object {
        const val TAG = "InviteKeys"
        val FEATURE = setOf(MediatorFeature.PREKEY)
        val TRANSIENT_CODES = setOf(NackCode.RATE_LIMITED, NackCode.UNAVAILABLE, NackCode.STALE_SESSION, NackCode.REPLAYED)
    }
}
