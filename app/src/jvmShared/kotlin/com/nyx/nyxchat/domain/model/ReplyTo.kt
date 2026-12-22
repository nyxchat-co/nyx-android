package com.nyx.nyxchat.domain.model

/**
 * What a reply quotes: the message it answers, as the sender saw it (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * @property id The DIDComm id of the original message. It is unique per sender only, so it names
 * the original together with [senderId] (a [MessageRef]), never alone
 * @property senderId The DID the original travelled under ([Message.wireSenderId]), as the replier knew it
 * @property kind What the original was, so a quote of a photo can say so without the photo
 * @property text The original's text or caption, at most [ReplyToCodec.MAX_SNIPPET_CODE_POINTS]
 * code points; null for media without a caption. The wire snippet a quote falls back to when the
 * original is not stored on this device.
 */
data class ReplyTo(
    val id: String,
    val senderId: String,
    val kind: ReplyKind,
    val text: String? = null,
)

/** What the quoted message was. Anything a peer sends that is not one of these reads as [TEXT]. */
enum class ReplyKind(val wire: String) {
    TEXT("text"),
    IMAGE("image"),
    VOICE("voice"),
    FILE("file"),
    ;

    companion object {
        fun fromWire(value: String?): ReplyKind = entries.firstOrNull { it.wire == value } ?: TEXT
    }
}
