package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.domain.model.InboundReceivedAt
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Pure parsing of the frames the mediator writes to the socket, kept separate from
 * [WebSocketManager] so the wire contract can be exercised without a live socket.
 *
 * The mediator can hand the client four shapes:
 *  - `{"delivery_id": "<uuid>", "json": { ...JWE... }}` — a queued message on a mediator that
 *    issues delivery ids.
 *  - `{"json": { ...JWE... }}` — the same, on an older mediator.
 *  - a bare JWE object — the mediator's own direct frames: its ACKs, NACKs and content replies.
 *  - a bare plain-text string — an auth rejection, which is not DIDComm at all.
 *
 * The mediator builds every queued delivery in `build_delivery_frame`. From 1.2.7 a delivery frame
 * has exactly the members `delivery_id`, `json` and, when the stored object has one, `jws`: a forward's
 * JSON attachment is stored as `{"json": <JWE>}`, which gives the first shape above, and any other
 * stored payload is wrapped whole as the `json` string. Up to 1.2.6 a stored JSON object arrived as
 * itself with `delivery_id` inserted as a top-level member. Its serde_json relays numbers
 * verbatim (`arbitrary_precision`), so a sender could have such a mediator queue an object that
 * org.json refuses to read at all, such as one with a `"x":1e999` member. For such a frame [parse] reads the
 * `delivery_id` straight from the text, so the delivery is still ACKed by the id the mediator
 * issued and still counts as a queued delivery.
 *
 * [lane] tells the shapes apart on OkHttp's reader thread, before a frame is queued: a JSON object
 * with neither `delivery_id` nor `json` at its top level is a direct frame and goes to the control
 * stage, and everything else to the main lane.
 */
internal object MediatorEnvelope {

    private const val FIELD_DELIVERY_ID = "delivery_id"
    private const val FIELD_JSON = "json"
    private const val FIELD_IDS = "ids"

    /**
     * An inbound frame split into the mediator's delivery id (when it issued one), the DIDComm
     * payload to unpack, and the key that recognises the same stored message across deliveries.
     *
     * @property redeliveryKey the same text for every delivery of one stored message. The mediator
     *   mints a fresh `delivery_id` for each delivery, reclaims included, so the frame as a whole
     *   changes every time and this key leaves that id out. It is the `json` member's text when
     *   the frame has one, the same value as [payload]; for a JSON object with no `json` member,
     *   that object with its `delivery_id` member removed, serialised compact; and for a frame
     *   that is not a JSON object, the frame itself; and for an object `org.json` cannot write
     *   back (the mediator's serde_json is built with `arbitrary_precision` and relays a number
     *   such as `1e+999` inside an array, which org.json reads but cannot print) or cannot read
     *   at all (the same number as an object member), the frame's text with the `delivery_id`
     *   member cut out, so the key still holds across deliveries. [UnpackAttempts] counts
     *   transient unpack failures per frame against it.
     * @property hasJsonMember true when the frame is a JSON object org.json reads with a top-level
     *   `json` member, the wrapper of a queued delivery
     * @property receivedAt when the mediator accepted the message from its sender, the top-level
     *   `received_at` of a delivery frame (unix milliseconds), or null when the frame has none, an
     *   older mediator sent none, or the value is not a JSON integer in a sane range
     *   ([InboundReceivedAt.parse]). A frame org.json cannot read has none, and neither has one
     *   with no `json` member: that frame is the payload itself, which the sender wrote, where the
     *   mediator's wrapper (`build_delivery_frame`) always has the member.
     */
    data class Inbound(
        val deliveryId: String?,
        val payload: String,
        val redeliveryKey: String,
        val hasJsonMember: Boolean = false,
        val receivedAt: Long? = null,
    ) {
        /**
         * True when the frame has the shape of a queued delivery: a top-level `delivery_id`, or the
         * `json` member an older mediator wraps a delivery in. A direct frame of the mediator's has
         * neither.
         */
        val isQueuedShape: Boolean
            get() = deliveryId != null || hasJsonMember
    }

    /**
     * The inbound stage a frame goes to ([lane]). `docs/protocols/calls.md`, "On the device" adds a call lane for frames whose
     * top-level `lane` is `"call"`.
     */
    enum class Lane {
        /** Queued deliveries, and every frame that is not one closed JSON object: decoded and handled in socket order. */
        MAIN,

        /** Direct frames of the mediator's, decoded apart from the queued deliveries so an answer never waits behind them. */
        CONTROL,
    }

    /**
     * The stage [frame] goes to: [Lane.CONTROL] for a JSON object that closes and has no top-level
     * key spelled exactly `delivery_id` or `json`, the shape of the mediator's direct frames (a bare
     * JWE), and [Lane.MAIN] for everything else: a queued delivery, the plain-text auth rejection,
     * and any text that is not one JSON object or never closes.
     *
     * It runs on OkHttp's reader thread for every frame, so it walks the text once, with the same
     * tracking of strings, escapes and depth as [topLevelDeliveryId], and returns at the first
     * top-level `delivery_id` or `json` key, where a queued delivery usually starts. It parses
     * nothing, copies nothing and never throws. A key is a string directly inside the top-level
     * object followed by optional whitespace and `:`, so a string value spelled like one does not
     * count. A key spelled with escapes does not match here; the control stage hands a frame whose
     * parse finds a queued shape ([Inbound.isQueuedShape]) back to the main lane.
     */
    fun lane(frame: String): Lane {
        var index = skipJsonWhitespace(frame, 0)
        if (index >= frame.length || frame[index] != '{') return Lane.MAIN

        var depth = 0
        while (index < frame.length) {
            when (frame[index]) {
                '"' -> {
                    val close = closingQuote(frame, index) ?: return Lane.MAIN
                    if (depth == 1 && isQueueKeyText(frame, index + 1, close)) {
                        val colon = skipJsonWhitespace(frame, close + 1)
                        if (colon < frame.length && frame[colon] == ':') return Lane.MAIN
                    }
                    index = close + 1
                    continue
                }
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) return Lane.CONTROL
                }
            }
            index++
        }
        return Lane.MAIN
    }

    /** True when the raw text of [text] from [start] to [end] (exclusive) is exactly `delivery_id` or `json`. */
    private fun isQueueKeyText(text: String, start: Int, end: Int): Boolean {
        val length = end - start
        return (length == FIELD_DELIVERY_ID.length && text.startsWith(FIELD_DELIVERY_ID, start)) ||
            (length == FIELD_JSON.length && text.startsWith(FIELD_JSON, start))
    }

    /**
     * Split an inbound frame into [Inbound].
     *
     * `delivery_id` is a sibling of the existing `json` wrapper, so a frame may carry the wrapper
     * with or without a delivery id and vice versa. Anything that is not a JSON object passes
     * through untouched. A frame org.json cannot read goes to [unreadable].
     */
    fun parse(frame: String): Inbound {
        val wrapper = try {
            JSONObject(frame)
        } catch (e: Exception) {
            return unreadable(frame)
        }

        val deliveryId = wrapper.optString(FIELD_DELIVERY_ID).takeIf { it.isNotBlank() }

        // Android's org.json reads values it cannot write back, such as a bare NaN in an array, and
        // its toString() then hands back null. Such a frame is passed on whole: the unpack fails on
        // it and settles it like any other frame that can never be opened.
        val payload = when {
            wrapper.optJSONObject(FIELD_JSON) != null -> {
                val jsonMember: String? = wrapper.getJSONObject(FIELD_JSON).toString()
                jsonMember ?: frame
            }
            wrapper.has(FIELD_JSON) -> wrapper.optString(FIELD_JSON)
            // A frame with no `json` member is itself the payload (e.g. a bare JWE object).
            else -> frame
        }

        // The `json` member is the stored message itself and reads the same on every delivery. A
        // frame without one is the payload whole, so a `delivery_id` in it comes out of the key.
        // Android's org.json reads values it cannot write back, such as a bare NaN in an array,
        // and its toString() then hands back null; such a frame is keyed on the frame itself.
        val redeliveryKey =
            if (wrapper.has(FIELD_JSON)) {
                payload
            } else {
                val withoutDeliveryId: String? = wrapper.apply { remove(FIELD_DELIVERY_ID) }.toString()
                withoutDeliveryId ?: withoutDeliveryIdText(frame, deliveryId)
            }

        return Inbound(
            deliveryId = deliveryId,
            payload = payload,
            redeliveryKey = redeliveryKey,
            hasJsonMember = wrapper.has(FIELD_JSON),
            receivedAt = if (wrapper.has(FIELD_JSON)) InboundReceivedAt.parse(wrapper.opt(InboundReceivedAt.FIELD_RECEIVED_AT)) else null,
        )
    }

    /**
     * A frame org.json cannot read at all. The frame is the payload whole, as it is for a readable
     * object without a `json` member: Navia's JWE parser ignores members it does not know, the
     * mediator's `delivery_id` and whatever stopped org.json alike, so a frame whose top level is
     * itself a JWE unpacks when its JWE members are sound (one whose JWE sits under `json` fails to
     * unpack and is settled by the recovered delivery id), and a cut-down copy would only risk handing Navia text that differs
     * from what arrived. The delivery id comes from [topLevelDeliveryId], and the redelivery key
     * is the frame's text without it ([withoutDeliveryIdText]), as for an object org.json reads
     * but cannot write back. When the text holds no such member, the frame keeps no delivery id
     * and is its own key.
     */
    private fun unreadable(frame: String): Inbound {
        val deliveryId = topLevelDeliveryId(frame)
        return Inbound(
            deliveryId = deliveryId,
            payload = frame,
            redeliveryKey = withoutDeliveryIdText(frame, deliveryId),
        )
    }

    /**
     * The value of the top-level `delivery_id` string member of [frame], read from the text
     * itself, or null when there is none. It serves a frame org.json refuses to read, such as an
     * object with a `1e999` member, which the mediator's `arbitrary_precision` serde_json relays
     * and `build_delivery_frame` still gives a `delivery_id`.
     *
     * The scan walks the text once, tracking whether it is inside a string (quotes and backslash
     * escapes) and how deep it is in `{ }` and `[ ]`. It matches only a key directly inside the
     * top-level object whose raw text is exactly `"delivery_id"`, followed by optional whitespace,
     * `:`, optional whitespace and a JSON string, which it decodes. A member of a nested object or
     * array, the same characters inside a string value, and an escaped spelling of the key do not
     * match. `build_delivery_frame` re-serialises the object, so the mediator's member has that
     * exact spelling at the top level, exactly once; a frame whose top level spells it more than
     * once, or gives it a value other than a string, is not one the mediator built and keeps no
     * delivery id. The scan stops where the top-level object closes.
     */
    private fun topLevelDeliveryId(frame: String): String? {
        var index = frame.indexOfFirst { !isJsonWhitespace(it) }
        if (index < 0 || frame[index] != '{') return null

        var depth = 0
        var keysFound = 0
        var value: String? = null
        while (index < frame.length) {
            when (frame[index]) {
                '"' -> {
                    val close = closingQuote(frame, index) ?: return null
                    val isDeliveryIdKey = depth == 1 &&
                        close - index - 1 == FIELD_DELIVERY_ID.length &&
                        frame.startsWith(FIELD_DELIVERY_ID, index + 1)
                    if (isDeliveryIdKey) {
                        val colon = skipJsonWhitespace(frame, close + 1)
                        if (colon < frame.length && frame[colon] == ':') {
                            keysFound++
                            val valueStart = skipJsonWhitespace(frame, colon + 1)
                            if (valueStart < frame.length && frame[valueStart] == '"') {
                                val valueEnd = closingQuote(frame, valueStart) ?: return null
                                value = decodeJsonString(frame.substring(valueStart, valueEnd + 1))
                                index = valueEnd + 1
                                continue
                            }
                        }
                    }
                    index = close + 1
                    continue
                }
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth == 0) break
                }
            }
            index++
        }
        return value?.takeIf { keysFound == 1 && it.isNotBlank() }
    }

    /** The index of the quote that closes the JSON string opening at [open], or null when it never closes. */
    private fun closingQuote(text: String, open: Int): Int? {
        var index = open + 1
        while (index < text.length) {
            when (text[index]) {
                '\\' -> index += 2
                '"' -> return index
                else -> index++
            }
        }
        return null
    }

    private fun skipJsonWhitespace(text: String, from: Int): Int {
        var index = from
        while (index < text.length && isJsonWhitespace(text[index])) index++
        return index
    }

    private fun isJsonWhitespace(char: Char): Boolean = char == ' ' || char == '\t' || char == '\n' || char == '\r'

    /** [literal], a quoted JSON string, decoded, or null when its escapes are malformed. */
    private fun decodeJsonString(literal: String): String? = try {
        JSONTokener(literal).nextValue() as? String
    } catch (e: JSONException) {
        null
    }

    /**
     * The frame's text with the mediator's `delivery_id` member cut out, for a frame org.json
     * read but cannot write back (a number such as `1e+999` inside an array) or cannot read at
     * all (the same number as an object member). The mediator mints the id itself, a UUID with
     * nothing to escape, and inserts it as one member, so removing that member and the comma next
     * to it leaves the same text for every delivery of the stored message. A frame with no
     * delivery id is its own key.
     */
    private fun withoutDeliveryIdText(frame: String, deliveryId: String?): String {
        if (deliveryId == null) return frame
        val member = "\"$FIELD_DELIVERY_ID\":\"$deliveryId\""
        val at = frame.indexOf(member)
        if (at < 0) return frame
        val end = at + member.length
        return when {
            frame.startsWith(",", end) -> frame.removeRange(at, end + 1)
            at > 0 && frame[at - 1] == ',' -> frame.removeRange(at - 1, end)
            else -> frame.removeRange(at, end)
        }
    }

    /**
     * Decide what to put in our ACK's `body.ids`.
     *
     * The mediator keys its delivery window on the `delivery_id` it issued, so that is the value
     * it matches against. When it issued none (older mediator), the inner DIDComm message id is
     * the only thing both sides share.
     */
    fun ackTargetFor(deliveryId: String?, innerMessageId: String): String = ackTargetFor(deliveryId) ?: innerMessageId

    /**
     * The `delivery_id` to ACK for a frame whose inner message is unknown, such as one that failed
     * to unpack, or null when the mediator issued none. The delivery id is then the only value the
     * mediator can match, and there is no inner message id to fall back to.
     */
    fun ackTargetFor(deliveryId: String?): String? = deliveryId?.takeIf { it.isNotBlank() }

    /**
     * Read `body.ids` out of an ACK body. The mediator declares it as a set of strings, so a
     * missing or wrong-typed field means "this ACK acknowledges nothing".
     */
    fun ackIds(body: String): List<String> {
        if (body.isBlank()) return emptyList()
        return try {
            val ids = JSONObject(body).optJSONArray(FIELD_IDS) ?: return emptyList()
            (0 until ids.length()).mapNotNull { index ->
                ids.optString(index).takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
