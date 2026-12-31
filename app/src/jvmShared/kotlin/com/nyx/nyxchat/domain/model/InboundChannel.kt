package com.nyx.nyxchat.domain.model

import org.json.JSONObject

/**
 * How an inbound peer message arrived, written into the handler document by the pipeline.
 *
 * A message in a ratchet frame (`navia-ratchet/1.0/msg`) reaches
 * the handlers as the inner message, with the outer envelope's proven sender, and is marked
 * [RATCHET]. A frame that arrived without the ratchet is [BARE]: the pipeline lets through only the
 * types of the allow-list (the `init` and the whistle handshake with an opener DID) and drops every
 * other, so a handler that must refuse a bare frame of a type that is bare in only one place, such
 * as a whistle `close`, asks [isRatchet].
 *
 * Like `received_at`, the field is the pipeline's to write: the document is built from the
 * unpacked fields, and nothing a peer sends can name it.
 */
object InboundChannel {

    /** Top-level field of the handler document. */
    const val FIELD_CHANNEL = "channel"

    const val RATCHET = "ratchet"
    const val BARE = "bare"

    /**
     * Top-level field of the handler document: the outer `created_time` in seconds, which Navia's
     * unpack checked is current. An `init` is ordered by it, and so is a contact's move to another DID.
     */
    const val FIELD_CREATED_TIME = "created_time"

    /** Whether [message] arrived without the ratchet: the pipeline marked it [BARE]. */
    fun isBare(message: JSONObject): Boolean = message.optString(FIELD_CHANNEL) == BARE

    /** Whether [message] came through the ratchet. */
    fun isRatchet(message: JSONObject): Boolean = message.optString(FIELD_CHANNEL) == RATCHET

    /** The outer `created_time` of [message] in seconds, or null when the pipeline wrote none. */
    fun createdTimeOf(message: JSONObject): Long? = if (message.has(FIELD_CREATED_TIME)) message.optLong(FIELD_CREATED_TIME) else null
}
