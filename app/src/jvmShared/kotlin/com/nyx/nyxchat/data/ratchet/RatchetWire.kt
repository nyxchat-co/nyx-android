package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import java.util.Base64

/**
 * The shapes of the ratchet layer on the wire.
 *
 * A peer message leaves as an ordinary DIDComm message of type [TYPE_MSG], `{v: 1, ct: <base64 of
 * the Olm envelope>}`, inside the authcrypt and forward layers Navia packs. The Olm plaintext is
 * the inner message, `{id, type, body, created_time}` (and `sent_at` on a resend or a replay,
 * [FIELD_SENT_AT]): the id is the message id and stays the
 * receiver's dedupe key, the outer id is random per frame. The inner message names no sender or
 * recipient: both come from the outer envelope's proven authcrypt sender and recipient.
 *
 * Only the [BARE_TYPES] go out, and are taken in, without the ratchet. Every other type, a contact's
 * `did-rebind` among them, exists only as an inner message of a session, and none of them is hinted.
 */
object RatchetWire {

    const val TYPE_MSG = "https://didcomm.org/navia-ratchet/1.0/msg"
    const val TYPE_INIT = "https://didcomm.org/navia-ratchet/1.0/init"

    /**
     * The inner message with no content that the acceptor of an `init` sends when it has nothing
     * else to say: the first frame in the new session, a pre-key message, which is what gives the
     * sender of the `init` its session. A handler ignores it; it is journaled and settled like any frame.
     */
    const val TYPE_HELLO = "https://didcomm.org/navia-ratchet/1.0/hello"

    /** The version of the outer body, `{v, ct}`. */
    const val VERSION = 1

    /**
     * The field that carries the time a message was written (epoch ms): in the envelope handed to
     * Navia's pack, and in the inner message. A resend of history and a replay of the outbox set
     * it; a first send is stamped by the receiver with the mediator's time.
     */
    const val FIELD_SENT_AT = InboundReceivedAt.FIELD_SENT_AT

    private const val FIELD_DEVICES = "devices"
    private const val FIELD_DL = "dl"
    private const val FIELD_ADM = "adm"

    /** The length of the tag of a device list, in bytes. */
    private const val DL_BYTES = 8

    /**
     * The types a peer frame may carry without the ratchet, in either direction: the `init` that
     * sets a session up, and the whistle handshake with the organisation's opener DID (the accept and
     * the `busy` answer), which holds no ratchet. A whistle `close` is bare only from an opener DID; the whistle handler checks that
     * ([com.nyx.nyxchat.data.repository.WhistleRepositoryImpl.handleWhistleClose]), the transport cannot.
     * The organisation's `thread-rebind` (`docs/protocols/whistles.md`, "Handshake messages") is not among them: it exists only
     * as an inner message of the thread's ratchet session. Mediator control frames are not peer frames and
     * never reach this check.
     */
    val BARE_TYPES: Set<String> = setOf(
        TYPE_INIT,
        DidCommTypes.WHISTLE_OPEN,
        DidCommTypes.WHISTLE_ACCEPT,
        DidCommTypes.WHISTLE_BUSY,
        DidCommTypes.WHISTLE_CLOSE,
    )

    /**
     * The types this device sends without the ratchet: [BARE_TYPES] less the organisation's own, and
     * the source's `erase` to the opener DID, which no session covers (`docs/protocols/whistles.md`).
     */
    val BARE_SEND_TYPES: Set<String> = setOf(TYPE_INIT, DidCommTypes.WHISTLE_OPEN, DidCommTypes.WHISTLE_ERASE)

    private val B64 = Base64.getEncoder()
    private val B64_DECODER = Base64.getDecoder()

    /**
     * The inner message of a peer frame. [dl] is the tag of the recipient's device list the sender used, null when it names none.
     * [adm] says that the sender, writing from a group DID, records the recipient as that group's admin.
     */
    class Inner(val id: String, val type: String, val body: String, val createdTime: Long?, val sentAt: Long? = null, val dl: String? = null, val adm: Boolean = false) {
        override fun toString(): String = "Inner(type=$type)"
    }

    /** The outer body `{v, ct}` carrying [ct], and the signed device list [devices] of a linked device's first pre-key message. */
    fun outerBody(ct: ByteArray, devices: ByteArray? = null): String = JSONObject()
        .put("v", VERSION)
        .put("ct", B64.encodeToString(ct))
        .apply { if (devices != null) put(FIELD_DEVICES, Base64Url.encode(devices)) }
        .toString()

    /** The device list an outer body carries in band, or null when it carries none or it is not base64url. */
    fun devicesOf(outerBody: String): ByteArray? = JsonText.objectOf(outerBody)?.let(::devicesOfInit)

    /** Puts the signed list of our linked devices into the body of an `init`, as the root announces its devices. */
    fun putDevicesOfInit(body: JSONObject, list: ByteArray) {
        body.put(FIELD_DEVICES, Base64Url.encode(list))
    }

    /** The signed device list an `init` body carries, or null when it carries none or it is not base64url. */
    fun devicesOfInit(body: JSONObject): ByteArray? = (body.opt(FIELD_DEVICES) as? String)?.let { Base64Url.decode(it) }

    /** The ciphertext of an outer body, or null when it is not `{v: 1, ct: <base64>}`. */
    fun ctOf(outerBody: String): ByteArray? = try {
        val json = JsonText.objectOf(outerBody)
        if (json == null || json.optInt("v", -1) != VERSION) {
            null
        } else {
            json.optString("ct", "").takeIf { it.isNotEmpty() }?.let { B64_DECODER.decode(it) }
        }
    } catch (e: IllegalArgumentException) {
        null
    }

    /** The Olm plaintext for the inner message [id], [type], [body], with the time it was written, [sentAt], when it is a resend or a replay, the [dl] tag of the recipient's device list, and [adm]. */
    fun innerBytes(id: String, type: String, body: String, createdTime: Long, sentAt: Long? = null, dl: String? = null, adm: Boolean = false): ByteArray = JSONObject()
        .put("id", id)
        .put("type", type)
        .put("body", body)
        .put("created_time", createdTime)
        .apply { if (sentAt != null) put(FIELD_SENT_AT, sentAt) }
        .apply { if (dl != null) put(FIELD_DL, dl) }
        .apply { if (adm) put(FIELD_ADM, true) }
        .toString()
        .toByteArray(Charsets.UTF_8)

    /**
     * The inner message in [plaintext], or null when it is not one: not a JSON object [JsonText.objectOf] reads, an id outside
     * `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", a missing type or a body that is not text. A `from` or `to` the
     * inner message carries is ignored, never trusted.
     */
    fun parseInner(plaintext: ByteArray): Inner? {
        val json = JsonText.objectOf(String(plaintext, Charsets.UTF_8)) ?: return null
        val id = json.optString("id", "")
        val type = json.optString("type", "")
        val body = json.opt("body")
        if (!MessageId.isValid(id) || type.isEmpty() || body !is String) return null
        return Inner(
            id,
            type,
            body,
            if (json.has("created_time")) json.optLong("created_time") else null,
            json.opt(FIELD_SENT_AT).let { if (it is Int || it is Long) (it as Number).toLong() else null },
            (json.opt(FIELD_DL) as? String)?.takeIf { Base64Url.decode(it, DL_BYTES) != null },
            json.opt(FIELD_ADM) == true,
        )
    }
}
