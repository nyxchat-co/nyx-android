package com.nyx.nyxchat.domain.control

import org.json.JSONObject

/**
 * The mark of a document that a `sync` item (protocol 7.7) carries to the inbound handlers: a
 * message our own other device sent in a chat. Such a document has `from` set to the DID this
 * device speaks as in that chat, and the handlers apply it as sent by us: no unread, no
 * notification, no receipt.
 *
 * Only the sync applier writes the mark, into a document it builds itself. A document the inbound
 * pipeline builds from an unpacked frame never has it, so nothing a peer sends can claim it.
 */
object InboundSync {

    private const val FIELD_CONV = "sync_conv"
    private const val FIELD_LATE = "sync_late"
    private const val FIELD_SENT_AT = "sync_sent_at"

    /** How far behind our clock a relayed message is received before it counts as late. */
    const val LATE_AFTER_MS = 5L * 60 * 1000

    /** [document] marked as a message relayed long after the main device received it: it notifies nobody as it is stored. */
    fun markLate(document: JSONObject): JSONObject = document.put(FIELD_LATE, true)

    fun isLate(document: JSONObject): Boolean = document.optBoolean(FIELD_LATE, false)

    /** [document] marked as our own device's message in [conversationId], which left that device at [sentAt] where it said. */
    fun mark(document: JSONObject, conversationId: String, sentAt: Long? = null): JSONObject = document.put(FIELD_CONV, conversationId).putOpt(FIELD_SENT_AT, sentAt)

    /** When a marked document left our other device, or null where that one did not say. */
    fun sentAtOf(document: JSONObject): Long? = document.optLong(FIELD_SENT_AT).takeIf { it > 0 }

    /** The chat a marked document belongs to, or null for a document from a peer. */
    fun conversationOf(document: JSONObject): String? = document.optString(FIELD_CONV, "").ifBlank { null }
}
