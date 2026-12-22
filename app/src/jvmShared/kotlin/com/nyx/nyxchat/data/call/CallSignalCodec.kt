package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.attachments.CompactJsonSize
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.model.CallEndReason
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.domain.call.model.RenegotiationReason
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** The rule of `docs/protocols/calls.md`, "The call protocol `navia-call/1.0`" a body broke. It names a member, never its value. */
enum class CallSignalRejection {
    BODY_TOO_LARGE,

    /** Not a `navia-call/1.0` type this version knows. */
    TYPE,
    CALL_ID,
    SEQ,
    REV,
    MEDIA,
    SDP,
    UFRAG,

    /** `candidates` is missing, not an array, too long, or empty without `complete`. */
    CANDIDATES,

    /** An entry of `candidates` is not a valid candidate object. */
    CANDIDATE,
    COMPLETE,
    REASON,

    /** `sharing` is missing or not a boolean. */
    SHARING,
}

sealed interface CallSignalParseResult {
    data class Valid(val signal: CallSignal) : CallSignalParseResult

    /** The message is dropped: ACKed, nothing stored, nothing sent back. */
    data class Invalid(val reason: CallSignalRejection) : CallSignalParseResult
}

sealed interface CallSignalEncodeResult {
    data class Encoded(val type: String, val body: JSONObject) : CallSignalEncodeResult {
        override fun toString(): String = "Encoded(type=$type)"
    }

    /** The signal breaks a rule a receiver would drop it for, or is over the sender's body budget. */
    data class Invalid(val reason: CallSignalRejection) : CallSignalEncodeResult
}

/**
 * Builds, parses and validates the bodies of the `https://didcomm.org/navia-call/1.0` messages
 * (`docs/protocols/calls.md`, "The call protocol `navia-call/1.0`").
 *
 * [parse] is the receiver's side, after Navia reported the message authenticated and the calls protocol
 * peer checks passed: the body, by the size it had on the wire, then every member of its type.
 * [encode] holds outgoing signals to the same table, so this app never sends what a receiver
 * would drop, and keeps the body inside the sender's budget.
 *
 * Readings this code takes where the calls protocol leaves room, each written down so the design can settle it:
 * - A member that is JSON `null` is read as absent; unknown members are ignored.
 * - Integers must be JSON integers that fit a `Long`: `1.0`, `1e3`, strings and booleans fail.
 *   `seq` and `rev` start at 1, and an offer's `rev` is exactly 1.
 * - `media` is an array of at most 8 strings that holds `"audio"`; `"video"` makes it a video
 *   call, and other strings are ignored, so a later medium does not break this version. A missing
 *   `media` reads as audio, as on iOS.
 * - `sdp` holds 1 to 32 768 characters (UTF-16 units; libwebrtc writes ASCII).
 * - `ufrag` is RFC 8839's `ice-ufrag`: 4 to 256 ice-chars.
 * - Each candidate has a `candidate` of 1 to 512 characters, an optional `sdp_mid` of 1 to 32
 *   characters (iOS omits it when its candidate has none) and an `sdp_m_line_index` from 0 to 63. Whether it is a relay candidate is the receiver's
 *   candidate filter's business, not the codec's.
 * - `complete` is optional and false when absent. An `ice` with no candidates must be complete.
 * - An unknown `end` reason reads as `failed`; an `end` with no reason reads as `hangup`, as on iOS. An unknown
 *   `renegotiate` reason reads as an ICE restart, so the relay-only guard runs again after it.
 * - `screen_share` carries `sharing`, a JSON boolean that must be present; it changes no description.
 * - The receiver holds the body to the inner message's limit: under 49 152 bytes. The sender
 *   holds it to [SENDER_MAX_BODY_BYTES], which leaves room for the id, the type and two DIDs of
 *   up to 2 048 bytes each, so the whole inner message stays under 48 KiB.
 */
@Singleton
class CallSignalCodec @Inject constructor() {

    /**
     * Parses the body of a message of [type]. Never throws; anything unexpected is
     * [CallSignalParseResult.Invalid].
     *
     * [bodyBytes] is the UTF-8 length of the body text the Navia FFI hands over, measured before
     * anything parses it: `org.json` rewrites numbers it cannot hold, so no length measured from
     * [body] can stand in (see `AttachmentDescriptorCodec.parse`).
     */
    fun parse(type: String, body: JSONObject, bodyBytes: Int): CallSignalParseResult {
        if (bodyBytes !in 0 until CallConstants.MAX_INNER_MESSAGE_BYTES) return CallSignalParseResult.Invalid(CallSignalRejection.BODY_TOO_LARGE)
        val kind = KINDS[type] ?: return CallSignalParseResult.Invalid(CallSignalRejection.TYPE)
        return try {
            CallSignalParseResult.Valid(signal(kind, body))
        } catch (e: Rejected) {
            CallSignalParseResult.Invalid(e.reason)
        }
    }

    /** The type and body for [signal], checked against the same rules as [parse]. */
    fun encode(signal: CallSignal): CallSignalEncodeResult {
        val body = JSONObject().apply {
            put(FIELD_CALL_ID, signal.callId.value)
            put(FIELD_SEQ, signal.seq)
        }
        val kind = when (signal) {
            is CallSignal.Offer -> {
                body.put(FIELD_REV, OFFER_REV)
                body.put(FIELD_MEDIA, mediaArray(signal.media))
                body.put(FIELD_SDP, signal.sdp)
                Kind.OFFER
            }
            is CallSignal.Answer -> {
                body.put(FIELD_REV, signal.rev)
                body.put(FIELD_MEDIA, mediaArray(signal.media))
                body.put(FIELD_SDP, signal.sdp)
                Kind.ANSWER
            }
            is CallSignal.Ice -> {
                body.put(FIELD_UFRAG, signal.ufrag)
                body.put(FIELD_CANDIDATES, JSONArray(signal.candidates.map(::candidateObject)))
                body.put(FIELD_COMPLETE, signal.complete)
                Kind.ICE
            }
            is CallSignal.Renegotiate -> {
                body.put(FIELD_REV, signal.rev)
                body.put(FIELD_REASON, RENEGOTIATION_REASONS.getValue(signal.reason))
                body.put(FIELD_MEDIA, mediaArray(signal.media))
                body.put(FIELD_SDP, signal.sdp)
                Kind.RENEGOTIATE
            }
            is CallSignal.End -> {
                body.put(FIELD_REASON, END_REASONS.getValue(signal.reason))
                Kind.END
            }
            is CallSignal.ScreenShare -> {
                body.put(FIELD_SHARING, signal.sharing)
                Kind.SCREEN_SHARE
            }
            is CallSignal.Ringing -> Kind.RINGING
        }
        try {
            signal(kind, body)
        } catch (e: Rejected) {
            return CallSignalEncodeResult.Invalid(e.reason)
        }
        if (CompactJsonSize.of(body, SENDER_MAX_BODY_BYTES) > SENDER_MAX_BODY_BYTES) return CallSignalEncodeResult.Invalid(CallSignalRejection.BODY_TOO_LARGE)
        return CallSignalEncodeResult.Encoded(kind.type, body)
    }

    private fun signal(kind: Kind, body: JSONObject): CallSignal {
        val callId = (body.optional(FIELD_CALL_ID) as? String)?.let(CallId::parse) ?: reject(CallSignalRejection.CALL_ID)
        val seq = body.integer(FIELD_SEQ)?.takeIf { it >= 1 } ?: reject(CallSignalRejection.SEQ)
        return when (kind) {
            Kind.OFFER -> {
                if (body.integer(FIELD_REV) != OFFER_REV) reject(CallSignalRejection.REV)
                CallSignal.Offer(callId, seq, media(body), sdp(body))
            }
            Kind.ANSWER -> CallSignal.Answer(callId, seq, rev(body), media(body), sdp(body))
            Kind.ICE -> ice(callId, seq, body)
            Kind.RENEGOTIATE -> {
                val rev = rev(body)
                val reason = body.optional(FIELD_REASON) as? String ?: reject(CallSignalRejection.REASON)
                CallSignal.Renegotiate(callId, seq, rev, RENEGOTIATION_REASONS_BY_WIRE[reason] ?: RenegotiationReason.ICE_RESTART, media(body), sdp(body))
            }
            Kind.END -> {
                // No reason at all is a hang-up, on both platforms; a reason of another type or an unknown one is not
                val reason = when (val raw = body.optional(FIELD_REASON)) {
                    null -> null
                    is String -> raw
                    else -> reject(CallSignalRejection.REASON)
                }
                CallSignal.End(callId, seq, if (reason == null) CallEndReason.HANGUP else END_REASONS_BY_WIRE[reason] ?: CallEndReason.FAILED)
            }
            Kind.SCREEN_SHARE -> CallSignal.ScreenShare(callId, seq, body.optional(FIELD_SHARING) as? Boolean ?: reject(CallSignalRejection.SHARING))
            Kind.RINGING -> CallSignal.Ringing(callId, seq)
        }
    }

    private fun ice(callId: CallId, seq: Long, body: JSONObject): CallSignal.Ice {
        val ufrag = body.optional(FIELD_UFRAG) as? String ?: reject(CallSignalRejection.UFRAG)
        if (!UFRAG.matches(ufrag)) reject(CallSignalRejection.UFRAG)

        val array = body.optional(FIELD_CANDIDATES) as? JSONArray ?: reject(CallSignalRejection.CANDIDATES)
        if (array.length() > CallConstants.MAX_ICE_CANDIDATES) reject(CallSignalRejection.CANDIDATES)
        val candidates = (0 until array.length()).map { index ->
            candidate(array.opt(index) as? JSONObject ?: reject(CallSignalRejection.CANDIDATE))
        }

        val complete = when (val value = body.optional(FIELD_COMPLETE)) {
            null -> false
            is Boolean -> value
            else -> reject(CallSignalRejection.COMPLETE)
        }
        if (candidates.isEmpty() && !complete) reject(CallSignalRejection.CANDIDATES)
        return CallSignal.Ice(callId, seq, ufrag, candidates, complete)
    }

    private fun candidate(value: JSONObject): IceCandidate {
        val line = value.optional(FIELD_CANDIDATE) as? String ?: reject(CallSignalRejection.CANDIDATE)
        if (line.length !in 1..CallConstants.MAX_CANDIDATE_CHARS) reject(CallSignalRejection.CANDIDATE)
        val mid = when (val raw = value.optional(FIELD_SDP_MID)) {
            null -> null
            is String -> raw.also { if (it.length !in 1..MAX_SDP_MID_CHARS) reject(CallSignalRejection.CANDIDATE) }
            else -> reject(CallSignalRejection.CANDIDATE)
        }
        val index = value.integer(FIELD_SDP_M_LINE_INDEX)?.takeIf { it in 0..MAX_M_LINE_INDEX } ?: reject(CallSignalRejection.CANDIDATE)
        return IceCandidate(line, mid, index.toInt())
    }

    private fun candidateObject(candidate: IceCandidate): JSONObject = JSONObject().apply {
        put(FIELD_CANDIDATE, candidate.candidate)
        candidate.sdpMid?.let { put(FIELD_SDP_MID, it) }
        put(FIELD_SDP_M_LINE_INDEX, candidate.sdpMLineIndex)
    }

    private fun media(body: JSONObject): CallMedia {
        // A missing `media` is an audio call, on both platforms
        val raw = body.optional(FIELD_MEDIA) ?: return CallMedia.AUDIO
        val array = raw as? JSONArray ?: reject(CallSignalRejection.MEDIA)
        if (array.length() !in 1..MAX_MEDIA_ENTRIES) reject(CallSignalRejection.MEDIA)
        var audio = false
        var video = false
        for (index in 0 until array.length()) {
            when (array.opt(index) as? String ?: reject(CallSignalRejection.MEDIA)) {
                MEDIA_AUDIO -> audio = true
                MEDIA_VIDEO -> video = true
            }
        }
        if (!audio) reject(CallSignalRejection.MEDIA)
        return if (video) CallMedia.VIDEO else CallMedia.AUDIO
    }

    private fun mediaArray(media: CallMedia): JSONArray = when (media) {
        CallMedia.AUDIO -> JSONArray(listOf(MEDIA_AUDIO))
        CallMedia.VIDEO -> JSONArray(listOf(MEDIA_AUDIO, MEDIA_VIDEO))
    }

    private fun sdp(body: JSONObject): String {
        val sdp = body.optional(FIELD_SDP) as? String ?: reject(CallSignalRejection.SDP)
        if (sdp.length !in 1..CallConstants.MAX_SDP_CHARS) reject(CallSignalRejection.SDP)
        return sdp
    }

    private fun rev(body: JSONObject): Long = body.integer(FIELD_REV)?.takeIf { it >= 1 } ?: reject(CallSignalRejection.REV)

    /** The member [name], with JSON `null` read as absent. */
    private fun JSONObject.optional(name: String): Any? = opt(name)?.takeUnless { it == JSONObject.NULL }

    /** The member [name] when it is a JSON integer that fits a `Long`. */
    private fun JSONObject.integer(name: String): Long? = when (val value = optional(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun reject(reason: CallSignalRejection): Nothing = throw Rejected(reason)

    /** Carries a failed rule out of the parse; no stack trace, it is not an error. */
    private class Rejected(val reason: CallSignalRejection) : Exception(null, null, false, false)

    private enum class Kind(val type: String) {
        OFFER(TYPE_OFFER),
        ANSWER(TYPE_ANSWER),
        ICE(TYPE_ICE),
        RENEGOTIATE(TYPE_RENEGOTIATE),
        END(TYPE_END),
        SCREEN_SHARE(TYPE_SCREEN_SHARE),
        RINGING(TYPE_RINGING),
    }

    companion object {
        /** Every call message type starts with this. */
        const val PROTOCOL = "https://didcomm.org/navia-call/1.0/"
        const val TYPE_OFFER = PROTOCOL + "offer"
        const val TYPE_ANSWER = PROTOCOL + "answer"
        const val TYPE_ICE = PROTOCOL + "ice"
        const val TYPE_RENEGOTIATE = PROTOCOL + "renegotiate"
        const val TYPE_END = PROTOCOL + "end"
        const val TYPE_SCREEN_SHARE = PROTOCOL + "screen_share"
        const val TYPE_RINGING = PROTOCOL + "ringing"

        /** Room the sender leaves for the inner message's id, type and JSON punctuation, beside its two DIDs. */
        private const val SENDER_ENVELOPE_RESERVE = 512

        /** The sender's body budget, 44,544 bytes: the 48 KiB inner message limit, less two DIDs and [SENDER_ENVELOPE_RESERVE]; iOS sends under the same number. */
        const val SENDER_MAX_BODY_BYTES = CallConstants.MAX_INNER_MESSAGE_BYTES - 2 * CallConstants.MAX_DID_BYTES - SENDER_ENVELOPE_RESERVE

        const val MAX_MEDIA_ENTRIES = 8
        const val MAX_SDP_MID_CHARS = 32
        const val MAX_M_LINE_INDEX = 63L

        /** Whether [type] belongs to the call protocol: the call lane takes only these, the main lane drops them. */
        fun isCallType(type: String): Boolean = type.startsWith(PROTOCOL)

        private const val OFFER_REV = 1L

        private const val FIELD_CALL_ID = "call_id"
        private const val FIELD_SEQ = "seq"
        private const val FIELD_REV = "rev"
        private const val FIELD_MEDIA = "media"
        private const val FIELD_SDP = "sdp"
        private const val FIELD_UFRAG = "ufrag"
        private const val FIELD_CANDIDATES = "candidates"
        private const val FIELD_CANDIDATE = "candidate"
        private const val FIELD_SDP_MID = "sdp_mid"
        private const val FIELD_SDP_M_LINE_INDEX = "sdp_m_line_index"
        private const val FIELD_COMPLETE = "complete"
        private const val FIELD_REASON = "reason"
        private const val FIELD_SHARING = "sharing"

        private const val MEDIA_AUDIO = "audio"
        private const val MEDIA_VIDEO = "video"

        private val KINDS: Map<String, Kind> = Kind.entries.associateBy { it.type }

        /** RFC 8839 `ice-ufrag`: 4 to 256 ice-chars. */
        private val UFRAG = Regex("[A-Za-z0-9+/]{4,256}")

        private val END_REASONS = mapOf(
            CallEndReason.HANGUP to "hangup",
            CallEndReason.CANCELLED to "cancelled",
            CallEndReason.TIMEOUT to "timeout",
            CallEndReason.DECLINED to "declined",
            CallEndReason.BUSY to "busy",
            CallEndReason.FAILED to "failed",
            CallEndReason.GLARE to "glare",
            CallEndReason.ELSEWHERE to "elsewhere",
        )
        private val END_REASONS_BY_WIRE: Map<String, CallEndReason> = END_REASONS.entries.associate { (reason, wire) -> wire to reason }

        private val RENEGOTIATION_REASONS = mapOf(
            RenegotiationReason.ICE_RESTART to "ice_restart",
            RenegotiationReason.MEDIA to "media",
        )
        private val RENEGOTIATION_REASONS_BY_WIRE: Map<String, RenegotiationReason> =
            RENEGOTIATION_REASONS.entries.associate { (reason, wire) -> wire to reason }
    }
}
