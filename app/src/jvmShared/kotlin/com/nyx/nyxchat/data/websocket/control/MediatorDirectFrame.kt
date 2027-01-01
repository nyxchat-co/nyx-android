package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.data.websocket.MediatorEnvelope
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure parsing of the bodies of the mediator's direct frames, the control plane's part of
 * `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle": the session in the ACK of the connection AUTH, the NACK, and the
 * `request_id` of a content reply. Each reads the body text the Navia FFI hands over and never
 * throws; a body that is not a JSON object reads as carrying nothing.
 */
internal object MediatorDirectFrame {

    private const val FIELD_SESSION = "session"
    private const val FIELD_NONCE = "nonce"
    private const val FIELD_FEATURES = "features"
    private const val FIELD_MIN_CLIENT = "min_client"
    private const val FIELD_PAY = "pay"
    private val EPOCH_FORMAT = Regex("[0-9]{4}-(0[1-9]|1[0-2])")
    private const val FIELD_RECOMMENDED_CLIENT = "recommended_client"
    private const val FIELD_LATEST_CLIENT = "latest_client"
    private const val FIELD_VAPID = "vapid"

    /** An uncompressed P-256 point, 65 bytes, in base64url without padding. */
    private const val VAPID_LENGTH = 87
    private const val FIELD_TYPE = "type"
    private const val FIELD_CHALLENGE = "challenge"
    private const val FIELD_POW = "pow"
    private const val FIELD_ALG = "alg"
    private const val FIELD_BITS_KNOWN = "bits_known"
    private const val FIELD_BITS_NEW = "bits_new"
    private const val FIELD_BITS_BOX = "bits_box"
    private const val MAX_OFFERED_BITS = 64L

    /** The type of the plaintext frame the mediator opens every socket with. */
    const val TYPE_HELLO = "https://didcomm.org/navia/1.0/hello"

    /** The longest challenge taken: 16 random bytes in unpadded base64url are 22 characters, so this is generous. */
    private const val MAX_CHALLENGE_LENGTH = 128

    /** The longest frame read as a hello: the real one is under 100 characters. */
    private const val MAX_HELLO_FRAME_LENGTH = 1024

    private const val FIELD_CLOSING = "closing"

    /** The longest frame read as a `closed` refusal: a closing of a DID of 1000 bytes is 1428 characters. */
    private const val MAX_CLOSED_FRAME_LENGTH = 2048

    /** The largest build number the wire carries: a `u32`. */
    private const val MAX_MIN_CLIENT = 0xFFFF_FFFFL
    private const val FIELD_CODE = "code"
    private const val FIELD_RETRY_AFTER = "retry_after_s"
    private const val FIELD_CLOSED = "closed"
    private const val FIELD_REQUEST_ID = "request_id"

    /** The longest nonce taken, as the mediator takes a control frame's `id` of 1–128 printable ASCII characters. */
    private const val MAX_NONCE_LENGTH = 128

    /**
     * A NACK's body.
     *
     * @property ids the ids of the frames it refuses, read by the rule of an ACK's `body.ids`
     *   ([MediatorEnvelope.ackIds])
     * @property retryAfterSeconds `retry_after_s` when it is a positive whole number and [code]
     *   may carry one ([NackCode.mayCarryRetryAfter]); null otherwise
     * @property closed `closed`, beside `gone`: the DID forwarded to was closed by its own signature
     */
    class Nack(
        val ids: List<String>,
        val code: NackCode,
        val retryAfterSeconds: Long?,
        val closed: Boolean = false,
    ) {
        override fun toString(): String = "Nack(code=${code.wire}, ids=${ids.size}, retryAfterSeconds=$retryAfterSeconds)"
    }

    /**
     * The session in [ackBody], the body of the ACK of a connection AUTH, or null when it carries
     * none: `session` is not an object, or its `nonce` is not a string of 1–128 printable ASCII
     * characters (`!`–`~`). The nonce is opaque here and goes back as it came. Of `features`, the
     * string entries this app knows are kept and every other entry skipped; a missing or ill-typed
     * `features` lists nothing.
     *
     * @param aheadMs this phone's clock ahead of the mediator's on the connection, or null when it is not known
     */
    fun sessionOf(ackBody: String, aheadMs: Long? = null): MediatorSession? {
        val session = JsonText.objectOf(ackBody)?.opt(FIELD_SESSION) as? JSONObject ?: return null
        val nonce = session.opt(FIELD_NONCE) as? String ?: return null
        if (nonce.length !in 1..MAX_NONCE_LENGTH || nonce.any { it !in '!'..'~' }) return null

        val listed = session.opt(FIELD_FEATURES) as? JSONArray
        val features = if (listed == null) {
            emptySet()
        } else {
            (0 until listed.length()).mapNotNullTo(mutableSetOf()) { index ->
                (listed.opt(index) as? String)?.let(MediatorFeature::fromWire)
            }
        }
        val vapid = if (MediatorFeature.UNIFIED_PUSH in features) vapidOf(session) else null
        return MediatorSession(
            nonce = nonce,
            features = features,
            minClient = buildNumberOf(session, FIELD_MIN_CLIENT),
            recommendedClient = buildNumberOf(session, FIELD_RECOMMENDED_CLIENT),
            latestClient = buildNumberOf(session, FIELD_LATEST_CLIENT),
            vapid = vapid,
            pay = if (MediatorFeature.PAY in features) payOf(session, aheadMs) else null,
        )
    }

    private fun payOf(session: JSONObject, aheadMs: Long?): MediatorPay? {
        val pay = session.opt(FIELD_PAY) as? JSONObject ?: return null
        val enforce = pay.opt("enforce") as? Boolean ?: return null
        val epoch = (pay.opt("epoch") as? String)?.takeIf { EPOCH_FORMAT.matches(it) } ?: return null
        return MediatorPay(enforce, epoch, aheadMs)
    }

    /**
     * The challenge of [frame], the mediator's hello (`{"type": TYPE_HELLO, "challenge": "<b64url>"}`),
     * or null when [frame] is not one: not a JSON object, another type, or a `challenge` that is not
     * a string of 1-128 characters of the base64url alphabet. The challenge is opaque here and goes
     * back as it came.
     */
    fun helloChallengeOf(frame: String): String? {
        if (frame.length > MAX_HELLO_FRAME_LENGTH) return null
        val fields = JsonText.objectOf(frame) ?: return null
        if (fields.opt(FIELD_TYPE) != TYPE_HELLO) return null
        val challenge = fields.opt(FIELD_CHALLENGE) as? String ?: return null
        if (challenge.length !in 1..MAX_CHALLENGE_LENGTH || !challenge.all(::isBase64Url)) return null
        return challenge
    }

    /**
     * The closing of [frame], the mediator's plaintext answer to the AUTH of a closed DID (`{"type": CLOSED, "closing": "<b64url>"}`),
     * or null when [frame] is not one. Anybody who reaches the mediator can write such a frame: it says something only once the
     * closing verifies for our own DID.
     */
    fun closingOf(frame: String): ByteArray? {
        if (frame.length > MAX_CLOSED_FRAME_LENGTH) return null
        val fields = JsonText.objectOf(frame) ?: return null
        if (fields.opt(FIELD_TYPE) != DidCommTypes.CLOSED) return null
        return (fields.opt(FIELD_CLOSING) as? String)?.let(Base64Url::decode)
    }

    /**
     * The proof-of-work offer of [frame], the hello of the mediator's onion listener
     * (`"pow": {"alg": "sha256", "bits_known": <n>, "bits_new": <n>}`), or null when [frame] is not a
     * hello or carries none. The numbers are whole numbers in `0..64`; anything else is no offer.
     * The algorithm is returned as written, so the caller refuses one it does not know.
     */
    fun helloPowOf(frame: String): PowOffer? {
        if (helloChallengeOf(frame) == null) return null
        val pow = JsonText.objectOf(frame)?.opt(FIELD_POW) as? JSONObject ?: return null
        val alg = pow.opt(FIELD_ALG) as? String ?: return null
        val known = bitsOf(pow.opt(FIELD_BITS_KNOWN)) ?: return null
        val new = bitsOf(pow.opt(FIELD_BITS_NEW)) ?: return null
        val box = bitsOf(pow.opt(FIELD_BITS_BOX))
        return PowOffer(alg, known, new, box)
    }

    private fun bitsOf(raw: Any?): Int? = when (raw) {
        is Int -> raw
        is Long -> raw.takeIf { it in 0..MAX_OFFERED_BITS }?.toInt()
        else -> null
    }?.takeIf { it in 0..MAX_OFFERED_BITS.toInt() }

    /**
     * The proof of work a hello asks of an AUTH: [alg], and the leading zero bits for an account the
     * mediator knows ([bitsKnown]), one it does not ([bitsNew]) and a new mailbox ([bitsBox], which a
     * hello of an older mediator does not name).
     */
    data class PowOffer(val alg: String, val bitsKnown: Int, val bitsNew: Int, val bitsBox: Int? = null)

    private fun isBase64Url(c: Char) = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_'

    /**
     * `vapid` of [session]: a string of 87 base64url characters, the 65 bytes of a P-256 point; null
     * when it is missing or anything else, which leaves UnifiedPush with nothing to register against.
     */
    private fun vapidOf(session: JSONObject): String? = (session.opt(FIELD_VAPID) as? String)?.takeIf { it.length == VAPID_LENGTH && it.all(::isBase64Url) }

    /**
     * The build number [field] of [session] (`min_client`, `recommended_client`, `latest_client`): a
     * whole number in `0..u32::MAX` that org.json reads as an `Int` or a `Long`. Missing, ill-typed
     * or out of range reads as 0, which names no build: a value this app cannot trust must not lock
     * it out of sending or raise a notice.
     */
    private fun buildNumberOf(session: JSONObject, field: String): Long {
        val value = when (val raw = session.opt(field)) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> return 0
        }
        return if (value in 0..MAX_MIN_CLIENT) value else 0
    }

    /**
     * The NACK in [body]. A `code` that is missing, not a string, or not spelled exactly as one
     * of the ten reads as [NackCode.UNAVAILABLE]. `retry_after_s` is kept only as a whole number
     * that org.json reads as an `Int` or a `Long`, above zero, beside a code that may carry it: a
     * fraction, a numeric string and a number past the `Long` range are dropped rather than
     * coerced.
     */
    fun nackOf(body: String): Nack {
        val fields = JsonText.objectOf(body)
        val code = NackCode.fromWire(fields?.opt(FIELD_CODE) as? String)
        val retryAfter = when (val raw = fields?.opt(FIELD_RETRY_AFTER)) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> null
        }?.takeIf { it > 0 && code.mayCarryRetryAfter }
        val closed = code == NackCode.GONE && fields?.opt(FIELD_CLOSED) == true
        return Nack(ids = MediatorEnvelope.ackIds(body), code = code, retryAfterSeconds = retryAfter, closed = closed)
    }

    /** The `request_id` by which a content reply names the request it answers, or null when it is missing, blank or not a string. */
    fun requestIdOf(body: String): String? = (JsonText.objectOf(body)?.opt(FIELD_REQUEST_ID) as? String)?.takeIf { it.isNotBlank() }
}
