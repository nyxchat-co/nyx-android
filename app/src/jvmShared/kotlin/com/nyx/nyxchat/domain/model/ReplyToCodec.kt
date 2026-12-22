package com.nyx.nyxchat.domain.model

import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * The `reply_to` object of a reply and the body it travels in (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"):
 * `{"text": "...", "reply_to": {"id", "from", "kind", "text"?}, "link_preview": {...}?, "timer": {...}?, "mentions": [...]?}`.
 * A plain message keeps its string body, so its frame is unchanged. A message with a link preview
 * ([LinkPreviewCodec]), a `timer` ([ChatTimerCodec]) or `mentions` ([MentionsCodec]) travels as an
 * object too, with or without a reply.
 *
 * Lives in the domain because the inbound handler splits a body with it and the mapper stores the
 * quote with it; both would otherwise reach across layers for a few lines of JSON.
 */
object ReplyToCodec {

    /** The longest snippet a quote carries, in code points, so a quote of a long message stays small. */
    const val MAX_SNIPPET_CODE_POINTS = 160

    /** The longest sender DID a quote carries, the organisation gateway's limit for a `from`. */
    const val MAX_DID_BYTES = 2048

    const val FIELD_TEXT = "text"
    const val FIELD_REPLY_TO = "reply_to"
    private const val FIELD_ID = "id"
    private const val FIELD_FROM = "from"
    private const val FIELD_KIND = "kind"

    /** [replyTo] as its `reply_to` JSON object. */
    fun toJson(replyTo: ReplyTo): JSONObject = JSONObject().apply {
        put(FIELD_ID, replyTo.id)
        put(FIELD_FROM, replyTo.senderId)
        put(FIELD_KIND, replyTo.kind.wire)
        val snippet = replyTo.text?.let(::snippetOf)
        if (!snippet.isNullOrEmpty()) put(FIELD_TEXT, snippet)
    }

    /** [replyTo] as the `reply_to` JSON text the database keeps. */
    fun encode(replyTo: ReplyTo): String = toJson(replyTo).toString()

    /**
     * The reply a `reply_to` JSON text or object holds, or null when it names no id. An unknown
     * kind reads as text, a missing sender as empty, and the snippet is cut to
     * [MAX_SNIPPET_CODE_POINTS] whatever the peer sent.
     */
    fun decode(json: String?): ReplyTo? {
        if (json.isNullOrBlank()) return null
        val parsed = parseWholeObject(json) ?: return null
        return decode(parsed)
    }

    fun decode(json: JSONObject): ReplyTo? {
        val id = json.optStringOrNull(FIELD_ID)?.takeIf { MessageId.isValid(it) } ?: return null
        val from = json.optStringOrNull(FIELD_FROM).orEmpty()
        // The gateway refuses a DID longer than this, so a longer one is not a sender we know
        if (from.toByteArray(Charsets.UTF_8).size > MAX_DID_BYTES) return null
        return ReplyTo(
            id = id,
            senderId = from,
            kind = ReplyKind.fromWire(json.optStringOrNull(FIELD_KIND)),
            text = json.optStringOrNull(FIELD_TEXT)?.let(::snippetOf)?.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * The body of an outgoing basic message: [text] itself for a plain message, and an object for
     * a reply or a message with a link preview. U+0000 is removed from every string.
     */
    fun bodyOf(text: String, replyTo: ReplyTo?, linkPreview: LinkPreview? = null, timer: ChatTimer? = null, mentions: List<Mention> = emptyList()): Any {
        val clean = MessageText.withoutNul(text)
        val kept = MentionsCodec.checked(mentions, clean)
        if (replyTo == null && linkPreview == null && timer == null && kept.isEmpty()) return clean
        return JSONObject().apply {
            put(FIELD_TEXT, clean)
            if (replyTo != null) put(FIELD_REPLY_TO, toJson(replyTo.copy(text = replyTo.text?.let(MessageText::withoutNul))))
            if (linkPreview != null) put(LinkPreviewCodec.FIELD_LINK_PREVIEW, LinkPreviewCodec.toJson(linkPreview))
            if (timer != null) put(ChatTimerCodec.FIELD_TIMER, ChatTimerCodec.toJson(timer))
            if (kept.isNotEmpty()) put(MentionsCodec.FIELD_MENTIONS, MentionsCodec.toJson(kept))
        }
    }

    /**
     * Whether the body [bodyOf] builds for these is over [MessageText.MAX_CHAT_TEXT_BYTES] once
     * serialised. The budget is checked on the whole object, never on the text alone.
     */
    fun isOverBudget(text: String, replyTo: ReplyTo?, linkPreview: LinkPreview?, timer: ChatTimer? = null, mentions: List<Mention> = emptyList()): Boolean {
        val body = bodyOf(text, replyTo, linkPreview, timer, mentions)
        return when (body) {
            is JSONObject -> body.toString().toByteArray(Charsets.UTF_8).size > MessageText.MAX_CHAT_TEXT_BYTES
            else -> MessageText.isOverChatBudget(body as String)
        }
    }

    /** An incoming body split into its text, its reply, its link preview, its timer and its mentions. */
    data class SplitBody(
        val text: String,
        val replyTo: ReplyTo?,
        val linkPreview: LinkPreview? = null,
        val timer: ChatTimer? = null,
        val mentions: List<Mention> = emptyList(),
    )

    /**
     * An incoming basic-message body split into its text, the reply it carries and its link preview.
     *
     * Only a whole JSON object with a string `text` and an object `reply_to`, `link_preview` or
     * `timer` counts as such a body; everything else, including a user's own text that happens to be
     * JSON, is returned verbatim with nothing else. A `reply_to` without a usable id leaves the text
     * alone and no quote. A `link_preview` that breaks [LinkPreviewCodec.decode]'s rules, or any
     * in a whistle thread ([isWhistle]), is dropped and the text kept. A `timer` is read as a
     * content message's ([ChatTimerCodec.ofMessage]): one that cannot be read is absent, and a
     * whistle's is ignored, because a whistle's timer is device-local and nothing on the wire sets it.
     * A `mentions` array makes the body an object when it is a JSON array, whatever it holds; its
     * entries are read only in a group ([isGroup]) and by [MentionsCodec.decode]'s rules.
     */
    fun splitBody(bodyText: String, isWhistle: Boolean = false, isGroup: Boolean = false): SplitBody {
        val trimmed = bodyText.trim()
        if (!trimmed.startsWith("{")) return SplitBody(bodyText, null)
        val obj = parseWholeObject(trimmed) ?: return SplitBody(bodyText, null)
        val text = obj.opt(FIELD_TEXT) as? String ?: return SplitBody(bodyText, null)
        val quote = obj.opt(FIELD_REPLY_TO) as? JSONObject
        val preview = obj.opt(LinkPreviewCodec.FIELD_LINK_PREVIEW) as? JSONObject
        val timer = obj.opt(ChatTimerCodec.FIELD_TIMER) as? JSONObject
        val mentions = obj.opt(MentionsCodec.FIELD_MENTIONS) as? JSONArray
        if (quote == null && preview == null && timer == null && mentions == null) return SplitBody(bodyText, null)
        return SplitBody(
            text = text,
            replyTo = quote?.let(::decode),
            linkPreview = preview?.let { LinkPreviewCodec.decode(it, text, isWhistle) },
            timer = if (isWhistle) null else ChatTimerCodec.ofMessage(timer),
            mentions = if (isGroup && !isWhistle) MentionsCodec.decode(mentions, text) else emptyList(),
        )
    }

    /** [text] cut to [MAX_SNIPPET_CODE_POINTS] code points without splitting a surrogate pair. */
    fun snippetOf(text: String): String {
        if (text.codePointCount(0, text.length) <= MAX_SNIPPET_CODE_POINTS) return text
        return text.substring(0, text.offsetByCodePoints(0, MAX_SNIPPET_CODE_POINTS))
    }

    // org.json is lenient (comments, single quotes, unquoted words, trailing text) and recursive, so
    // the text must pass JsonText's strict, bounded check first, and a value only counts when the
    // tokener has nothing left after it, the same rule the inbound pipeline applies to bodies.
    private fun parseWholeObject(text: String): JSONObject? {
        val trimmed = text.trim()
        if (!JsonText.isStrictBounded(trimmed)) return null
        return try {
            val tokener = JSONTokener(trimmed)
            val value = tokener.nextValue()
            if (!tokener.more()) value as? JSONObject else null
        } catch (e: JSONException) {
            null
        } catch (e: StackOverflowError) {
            null
        }
    }

    private fun JSONObject.optStringOrNull(name: String): String? = opt(name) as? String
}
