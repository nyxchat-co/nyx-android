package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.domain.attachment.FeaturesLimits
import com.nyx.nyxchat.domain.attachment.model.AttachmentCapabilities
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerFeatures
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** The rule of the attachments protocol a features body broke. It names a member, never its value. */
enum class FeaturesRejection {
    /** `features` is missing, not an array, or holds more than 32 entries. */
    FEATURES,

    /** An entry of `features` is not a string of 1 to 32 characters. */
    NAME,

    /** `attachments/1` is listed and `attachments` is not an object. */
    ATTACHMENTS,

    /** `send` or `receive` is missing, not an array, or holds something other than a string. */
    KINDS,

    /** `max_bytes` is missing or not a JSON integer of at least 0. */
    MAX_BYTES,
}

sealed interface PeerFeaturesParseResult {
    data class Valid(val features: PeerFeatures) : PeerFeaturesParseResult

    /** The message is dropped whole: ACKed, nothing stored, no receipt. */
    data class Invalid(val reason: FeaturesRejection) : PeerFeaturesParseResult
}

/**
 * Validates the `features` and `attachments` members of an organisation's accept (`docs/protocols/attachments.md`).
 *
 * Only the organisation's accept carries one now: [parse] reads its `features` and `attachments` members.
 *
 * Readings this code takes where the attachments protocol leaves room, each written down so the design can settle it:
 * - A member that is JSON `null` is read as absent, as in [AttachmentDescriptorCodec].
 * - A name's length counts Unicode scalar values, and a name has at least one.
 * - A `send` or `receive` entry naming a kind this build does not know is skipped and the message
 *   kept, so a newer peer does not read as having no features. An entry that is not a string fails.
 * - `max_bytes` must be a JSON integer that fits a `Long`; a value above the largest `padded_size`
 *   is kept as sent and held to that size where it is used.
 * - `attachments` is read only when `attachments/1` is listed; otherwise it is an unknown member.
 */
@Singleton
class PeerFeaturesCodec @Inject constructor() {

    /**
     * Validates the `features` and `attachments` members of a body, in the order of the rules of the
     * attachments protocol. Never throws; anything unexpected is [PeerFeaturesParseResult.Invalid].
     */
    fun parse(body: JSONObject): PeerFeaturesParseResult {
        val names = body.optional(FIELD_FEATURES) as? JSONArray ?: return invalid(FeaturesRejection.FEATURES)
        if (names.length() > FeaturesLimits.MAX_NAMES) return invalid(FeaturesRejection.FEATURES)

        val features = LinkedHashSet<String>(names.length())
        for (index in 0 until names.length()) {
            val name = names.opt(index) as? String ?: return invalid(FeaturesRejection.NAME)
            if (name.codePointCount(0, name.length) !in 1..FeaturesLimits.MAX_NAME_LENGTH) return invalid(FeaturesRejection.NAME)
            features += name
        }

        if (PeerFeatures.ATTACHMENTS_1 !in features) return PeerFeaturesParseResult.Valid(PeerFeatures(features))

        val attachments = body.optional(FIELD_ATTACHMENTS) as? JSONObject ?: return invalid(FeaturesRejection.ATTACHMENTS)
        val send = attachments.kinds(FIELD_SEND) ?: return invalid(FeaturesRejection.KINDS)
        val receive = attachments.kinds(FIELD_RECEIVE) ?: return invalid(FeaturesRejection.KINDS)
        val maxBytes = attachments.integer(FIELD_MAX_BYTES)?.takeIf { it >= 0 } ?: return invalid(FeaturesRejection.MAX_BYTES)
        return PeerFeaturesParseResult.Valid(PeerFeatures(features, AttachmentCapabilities(send, receive, maxBytes)))
    }

    /** The kinds named in the array [name], skipping names this build does not know; null when it is not an array of strings. */
    private fun JSONObject.kinds(name: String): Set<AttachmentKind>? {
        val entries = optional(name) as? JSONArray ?: return null
        val kinds = LinkedHashSet<AttachmentKind>()
        for (index in 0 until entries.length()) {
            val entry = entries.opt(index) as? String ?: return null
            AttachmentDescriptorCodec.KINDS[entry]?.let(kinds::add)
        }
        return kinds
    }

    /** The member [name], with JSON `null` read as absent. */
    private fun JSONObject.optional(name: String): Any? = opt(name)?.takeUnless { it == JSONObject.NULL }

    /** The member [name] when it is a JSON integer that fits a `Long`. */
    private fun JSONObject.integer(name: String): Long? = when (val value = optional(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun invalid(reason: FeaturesRejection) = PeerFeaturesParseResult.Invalid(reason)

    private companion object {
        const val FIELD_FEATURES = "features"
        const val FIELD_ATTACHMENTS = "attachments"
        const val FIELD_SEND = "send"
        const val FIELD_RECEIVE = "receive"
        const val FIELD_MAX_BYTES = "max_bytes"
    }
}
