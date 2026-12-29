package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundBodySize
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.JsonText
import com.nyx.nyxchat.utils.logging.Logger
import okio.utf8Size
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Builds the JSON document every inbound message handler reads, from the fields of an unpacked
 * DIDComm message. Kept pure (primitives in, [JSONObject] out, silent) so the body-decoding
 * rules run in a plain unit test, free of UniFFI types and a live socket.
 *
 * ## Why the body needs decoding
 * The Navia FFI hands the body over as text, and handlers read it with `optString("body")` or
 * `optJSONObject("body")`. Since AAR 1.3.3 a String body arrives as the text itself, so a basic
 * chat message (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet") reaches this object as `Hello`, ready for
 * `optString`. Object and array bodies, which every `navia-whistle/1.0`, `navia/1.0` and forward
 * message carries, arrive as their JSON text, so this object parses that text back into a
 * [JSONObject] or a [JSONArray]. A basic chat message body reaches the handlers as the exact text
 * that arrived, and so does every other body that is not one whole object or array.
 *
 * ## Why the parse is gated on the message type
 * At the 1.3.3 FFI a String body and an object body are the same thing, text: a chat typed as
 * `{"a":1}` and a receipt whose body is that object arrive identically. Android's `org.json` is
 * lenient on top of that. It reads `[ok]` as `["ok"]` and `{a:1}` as `{"a":1}`, and writing the
 * value back escapes slashes and drops whitespace, so parsing a chat body would rewrite text
 * org.json reads leniently, such as `[ok]`, `[edited]` or `{a:1}`. (Strict JSON text is already
 * turned into an object by the sender's Navia pack, `conversions.rs`, and arrives compact.)
 * [build] therefore
 * keeps a basic message body exactly as it arrived and parses the body of every other type, each
 * of which carries an object by protocol.
 *
 * ## Where the FFI body rule lives
 * navia `rust/navia-core/src/ffi/conversions.rs` (`body_to_ffi_text`) owns it: a string body
 * comes back verbatim, an object or array body as compact JSON text, and a number, bool or null
 * body as its JSON text (`42`, `true`, `null`). A body that merely looks like a JSON string
 * literal, such as `"quoted"` or `"a\nb"`, is the text the sender typed and stays the text that
 * arrived.
 *
 * ## Why the document carries no sender proof
 * `from` is plaintext chosen by whoever built the frame, so only the keys that sealed the frame
 * can prove it. Since Navia 2.0.0 `unpack` returns a message only when they did: it requires an
 * authcrypt layer, `from` present and equal to the DID of the key that authcrypted the frame, and
 * `created_time` and `expires_time` set and current. A frame that fails any of that does not unpack
 * and never reaches [build], so a document's `from` is always the proven sender and no handler
 * checks it again. The document carries no flag a peer could claim for itself, and [build] takes
 * none.
 *
 * ## Why the document carries the body's size
 * A body limit holds on the text that arrived, and the parsed body cannot show it: `org.json`
 * writes a number back in its own form, so a body made long by digits comes back short. [build]
 * therefore measures the FFI body text, before anything parses it, and writes its UTF-8 length
 * under `body_bytes` ([InboundBodySize]) for the handlers that hold a body to a size
 * (`docs/protocols/attachments.md`). The field is the pipeline's to write: only a document [build]
 * made carries it, and a handler that finds none drops the document.
 *
 * ## Why the document carries the channel
 * A peer message reaches the handlers either as the inner message of a ratchet frame or bare
 * ([InboundChannel]). The pipeline writes which, and the outer `created_time` of a bare frame, and
 * nothing a peer sends can name either: the document is built from the unpacked fields.
 *
 * ## Why the document carries the mediator's received time
 * A message that waited in the mediator's queue while the device was offline should be stamped
 * with when it was sent, not fetched. The delivery frame's `received_at` ([InboundReceivedAt]) is
 * written under the same name for the handlers that stamp a message. A resend of history also
 * carries the time the message was written (`sent_at`, from the sealed inner message), which the
 * same handlers stamp it with instead.
 */
internal object InboundMessageJson {

    private const val TAG = "InboundMessageJson"

    private const val FIELD_ID = "id"
    private const val FIELD_TYPE = "type"
    private const val FIELD_FROM = "from"
    private const val FIELD_TO = "to"
    private const val FIELD_VIA = "via"
    private const val FIELD_DL = "dl"
    private const val FIELD_BODY = "body"

    /** What the handlers get in place of a document `org.json` cannot write back: it names no type, so no handler claims it. */
    private const val EMPTY_DOCUMENT = "{}"

    /**
     * The handler-facing message: `id`, `type`, `from` (only when present), `to` as an array,
     * `body`, which is the text that arrived for a basic chat message and [bodyValue] of that text
     * for every other type (see "Why the parse is gated on the message type" above), the body
     * text's UTF-8 length (see "Why the document carries the body's size"). `from` is the sender
     * Navia proved (see "Why the document carries no sender proof"). A frame from a linked device of
     * the sender files under the sender's root: `from` and `to` are roots, and [via] is the device DID
     * the frame came through, the DID a reply that must reach that device goes to. [dl] is the tag of the list of our devices the sender used.
     */
    fun build(
        id: String,
        type: String,
        from: String?,
        to: List<String>,
        body: String,
        receivedAt: Long? = null,
        channel: String? = null,
        createdTime: Long? = null,
        sentAt: Long? = null,
        via: String? = null,
        dl: String? = null,
    ): JSONObject {
        val decodedBody = if (type == DidCommTypes.CHAT_MESSAGE) body else bodyValue(body)
        return JSONObject().apply {
            put(FIELD_ID, id)
            put(FIELD_TYPE, type)
            if (from != null) put(FIELD_FROM, from)
            if (via != null) put(FIELD_VIA, via)
            if (dl != null) put(FIELD_DL, dl)
            put(FIELD_TO, JSONArray(to))
            put(FIELD_BODY, decodedBody)
            put(InboundBodySize.FIELD_BODY_BYTES, body.utf8Size())
            if (receivedAt != null) put(InboundReceivedAt.FIELD_RECEIVED_AT, receivedAt)
            if (channel != null) put(InboundChannel.FIELD_CHANNEL, channel)
            if (createdTime != null) put(InboundChannel.FIELD_CREATED_TIME, createdTime)
            if (sentAt != null) put(InboundReceivedAt.FIELD_SENT_AT, sentAt)
        }
    }

    /**
     * Decodes the body text into a [JSONObject] or a [JSONArray] when the whole text is one, and
     * otherwise hands back the text that arrived as a [String]. [build] calls it for every type
     * except the basic chat message, whose body stays the text that arrived.
     *
     * Android's `org.json` is lenient: it reads unquoted words, single-quoted strings, `#`, `//`
     * and block comments and `=`/`;` separators. Parsing is therefore gated on the first
     * non-blank character being `{` or `[`, and a value only counts when it spans the whole text.
     * Body text such as `123`, `true`, `hello` or `"quoted"` always stays the text that arrived.
     * An object or array followed by anything at all, U+0000 or a comment included, keeps
     * the whole body as the text that arrived.
     */
    fun bodyValue(raw: String): Any {
        val text = raw.trim()
        if (text.isEmpty()) return raw
        return when (text[0]) {
            '{' -> parseWhole(text) { it as? JSONObject } ?: raw
            '[' -> parseWhole(text) { it as? JSONArray } ?: raw
            else -> raw
        }
    }

    /**
     * Parses exactly one JSON value spanning [text], or returns null.
     *
     * [text] arrives trimmed, so the value spans it exactly when the tokener has nothing left
     * after it ([JSONTokener.more] is false). [JSONTokener.nextClean] cannot answer that: it
     * returns U+0000 both at the end of the input and for a literal U+0000, and it skips `#`, `//`
     * and block comments on the way, so `{"a":1}` followed by U+0000 and more text, or by a
     * comment, would pass for a whole object.
     */
    private inline fun <T> parseWhole(text: String, pick: (Any?) -> T?): T? {
        // org.json recurses per nesting level, so a body of thousands of `[` would overflow the
        // stack: past the depth bound the body stays the text that arrived
        if (JsonText.exceedsLimits(text)) return null
        return try {
            val tokener = JSONTokener(text)
            val value = tokener.nextValue()
            if (!tokener.more()) pick(value) else null
        } catch (e: JSONException) {
            null
        } catch (e: StackOverflowError) {
            null
        }
    }

    /**
     * The text of a handler document, or [EMPTY_DOCUMENT] when `org.json` cannot write
     * [document] back: a peer body that carries a number org.json read but cannot print would
     * otherwise turn into a null the pipeline cannot hand on.
     */
    fun render(document: JSONObject): String {
        val text: String? = document.toString()
        if (text == null) {
            // Type only: the body is the peer's text, and a count of one is all the log needs.
            Logger.w(TAG, "Handler document cannot be written back (${document.optString(FIELD_TYPE)}); handing on an empty document")
        }
        return text ?: EMPTY_DOCUMENT
    }
}
