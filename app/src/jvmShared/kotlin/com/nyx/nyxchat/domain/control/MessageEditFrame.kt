package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.MentionsCodec
import com.nyx.nyxchat.domain.model.MessageId
import com.nyx.nyxchat.domain.model.MessageText
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One edit frame, read: the new [text] (and [linkPreview], when it has a usable one) of the
 * author's message [id], with the author's counter [at].
 */
class MessageEditFrame(val id: String, val at: Long, val text: String, val linkPreview: LinkPreview?, val mentions: List<Mention> = emptyList()) {
    // The words and the id of a message
    override fun toString(): String = "MessageEditFrame(hasPreview=${linkPreview != null})"
}

/**
 * The `message-edit` frame, `https://didcomm.org/navia/1.0/message-edit`, with the body
 * `{"id", "at", "text", "link_preview"?, "mentions"?}` (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The target is the
 * message stored under the proven sender and `id`, so only its author can edit it.
 */
object MessageEditCodec {

    const val TYPE_MESSAGE_EDIT = "https://didcomm.org/navia/1.0/message-edit"

    private const val FIELD_ID = "id"
    private const val FIELD_AT = "at"
    private const val FIELD_TEXT = "text"

    /**
     * The frame [body] holds, or null when it is to be dropped: the id breaks the message id rule,
     * `at` is not a positive JSON integer, or `text` is not a string with something to read in it,
     * holds U+0000, or is over the chat text budget ([MessageText.isOverChatBudget]). The limit of
     * the row the frame names, a caption's or a chat text's, is checked when it is applied.
     *
     * The link preview is read with the rules of a chat message's ([LinkPreviewCodec.decode]); one
     * that breaks them is simply not there, and the edited row ends with none. So are `mentions`
     * that break [MentionsCodec.decode]'s rules against the new text.
     */
    fun parse(body: JSONObject?): MessageEditFrame? {
        if (body == null) return null
        val id = (body.opt(FIELD_ID) as? String)?.takeIf { MessageId.isValid(it) } ?: return null
        val at = when (val raw = body.opt(FIELD_AT)) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> return null
        }.takeIf { it > 0 } ?: return null
        val text = body.opt(FIELD_TEXT) as? String ?: return null
        if (text.indexOf('\u0000') >= 0 || !MessageText.hasText(text) || MessageText.isOverChatBudget(text)) return null
        val preview = (body.opt(LinkPreviewCodec.FIELD_LINK_PREVIEW) as? JSONObject)?.let { LinkPreviewCodec.decode(it, text, isWhistle = false) }
        return MessageEditFrame(id, at, text, preview, MentionsCodec.decode(body.opt(MentionsCodec.FIELD_MENTIONS), text))
    }

    /**
     * The DIDComm document of a `message-edit` frame from [from] to [to], under a fresh id
     * ([frameId], never the id of the message it edits, or the inbound journal would take it for a
     * duplicate of that message). The body names the edited message [id], the author's counter
     * [at] and the new [text], without U+0000; the [linkPreview] goes along unless the body would
     * be over [MessageText.MAX_CHAT_TEXT_BYTES], in which case the text and the [mentions] still go. The pack stamps
     * its times, as for every control frame, so the frame is built again at each send.
     */
    fun frameOf(
        id: String,
        at: Long,
        text: String,
        linkPreview: LinkPreview?,
        mentions: List<Mention>,
        from: String,
        to: String,
        frameId: String = UUID.randomUUID().toString(),
    ): String {
        val clean = MessageText.withoutNul(text)
        val kept = MentionsCodec.checked(mentions, clean)
        fun body(preview: LinkPreview?) = JSONObject().apply {
            put(FIELD_ID, id)
            put(FIELD_AT, at)
            put(FIELD_TEXT, clean)
            if (preview != null) put(LinkPreviewCodec.FIELD_LINK_PREVIEW, LinkPreviewCodec.toJson(preview))
            if (kept.isNotEmpty()) put(MentionsCodec.FIELD_MENTIONS, MentionsCodec.toJson(kept))
        }
        val withPreview = body(linkPreview)
        val fitted = if (linkPreview != null && withPreview.toString().toByteArray(Charsets.UTF_8).size > MessageText.MAX_CHAT_TEXT_BYTES) body(null) else withPreview
        return JSONObject().apply {
            put("id", frameId)
            put("type", TYPE_MESSAGE_EDIT)
            put("from", from)
            put("to", JSONArray().put(to))
            put("body", fitted)
        }.toString()
    }
}
