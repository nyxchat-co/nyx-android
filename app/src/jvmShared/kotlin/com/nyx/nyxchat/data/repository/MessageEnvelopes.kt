package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.AttachmentPayload
import com.nyx.nyxchat.data.navia.WireLimits
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_BODY
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_FROM
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_ID
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_IDS
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_TO
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.FIELD_TYPE
import com.nyx.nyxchat.data.repository.MessageRepositoryImpl.Companion.TAG
import com.nyx.nyxchat.domain.control.ChatTimer
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.coroutineContext

// The DIDComm bodies MessageRepositoryImpl sends for chat messages, attachments and delivered
// receipts.

/**
 * The DIDComm envelope for an outgoing chat message.
 *
 * Built by hand for both the 1:1 and the group path so the message body is always carried as
 * an opaque string and the message id is always ours. Handing `NaviaManager.packRouted` raw
 * text lets it reinterpret user content as an envelope.
 *
 * The body leaves without U+0000 (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the organisation gateway drops a
 * basic message whose text carries one. Applied here rather than when the row is written, so
 * a resend of a row stored before this rule existed goes out clean as well.
 *
 * A reply carries its quote in the body, as an object (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"); the resend
 * paths come through here too, so a retried reply keeps it. A plain message's body stays the
 * string it always was.
 *
 * A link preview travels in the same object (`link_preview`). The body is measured whole, once
 * serialised, and the preview is dropped when it takes the body over
 * [com.nyx.nyxchat.domain.model.MessageText.MAX_CHAT_TEXT_BYTES]: the text still goes.
 *
 * A group message that names members carries them in the same object (`mentions`), which are
 * never dropped for size: they are a few dozen bytes each and the preview goes first.
 *
 * Once the chat's disappearing-messages setting has been changed, the body carries it as
 * `timer` ([MessageControlOps.timerOf], through [timerFor]).
 */
internal suspend fun MessageRepositoryImpl.chatEnvelope(message: Message): String {
    val content = WireLimits.withoutNul(message.content)
    // A message read back from the database has its preview without the picture, which is in its own table
    val stored = message.linkPreview?.let { p ->
        if (p.thumb == null && p.hasThumb) p.copy(thumb = messageDao.thumbOf(message.id)) else p
    }
    val timer = timerFor(message)
    val preview = stored?.takeUnless { ReplyToCodec.isOverBudget(content, message.replyTo, it, timer, message.mentions) }
    return JSONObject().apply {
        put(FIELD_ID, message.wireId)
        put(FIELD_TYPE, DidCommTypes.CHAT_MESSAGE)
        put(FIELD_BODY, ReplyToCodec.bodyOf(content, message.replyTo, preview, timer, message.mentions))
        putSentAt(this, message)
    }.toString()
}

/**
 * Adds the message's own time to [envelope] of a message written before its send ([WrittenEarlier]):
 * a resend of history, or a replay of the outbox. The receiver stores it where it was written, so
 * messages written offline sit in the order they were written even when their replays reach the
 * mediator in another order. A first send leaves it out: the receiver stamps it with the
 * mediator's time, which does not depend on this device's clock. So does every send of a
 * whistle's: the organisation files by its own clock, and the source's clock is no business of it.
 */
internal suspend fun MessageRepositoryImpl.putSentAt(envelope: JSONObject, message: Message) {
    if (coroutineContext[WrittenEarlier.Key] == null) return
    if (conversationDao.getConversationById(message.conversationId)?.type == ConversationType.WHISTLE.name) return
    envelope.put(RatchetWire.FIELD_SENT_AT, message.timestamp)
}

/**
 * The `timer` a send of [message] carries, and the lifetime its row holds is set to the same
 * [ChatTimer.secs] while its clock has not started: the row was stored with the setting of its
 * composing, and a retry, a replay or an upload that ended later goes out with the setting of
 * now, so the receiver's copy and ours would run different clocks.
 *
 * A row whose clock runs already keeps its lifetime, and so does its wire form: a resend of it
 * after a ratchet reset carries that lifetime, not the setting of now, so the receiver's copy
 * runs the clock ours does. Such a lifetime that is not the chat's setting travels one revision
 * below the chat's, which neither supersedes nor ties the setting a peer already has (the
 * receiver adopts a timer that wins and keeps its own otherwise), and as no timer at all when
 * the chat has had one change only.
 */
internal suspend fun MessageRepositoryImpl.timerFor(message: Message): ChatTimer? {
    val timer = MessageControlOps.timerOf(conversationDao.getConversationById(message.conversationId))
    val setting = timer?.secs?.takeIf { it > 0 }
    if (messageDao.stampLifetime(message.id, setting) > 0) return timer
    if (timer == null) return null
    val own = messageDao.getMessageById(message.id)?.ttlSecs
    if (own == setting) return timer
    if (timer.rev <= 1) return null
    return ChatTimer(secs = own ?: 0, rev = timer.rev - 1)
}

/**
 * The DIDComm envelope of an attachment message: its descriptor (`docs/protocols/attachments.md`, "Descriptor: `navia-media/1.0/attachment`") as the
 * body, a JSON object, under the message's own id. Built by hand for the reason [chatEnvelope]
 * is.
 */
internal suspend fun MessageRepositoryImpl.attachmentEnvelope(message: Message, payload: AttachmentPayload): String = JSONObject().apply {
    put(FIELD_ID, message.wireId)
    put(FIELD_TYPE, DidCommTypes.ATTACHMENT)
    put(FIELD_BODY, payload.descriptor)
    putSentAt(this, message)
}.toString()

/** The payload of [message] for [recipientDids], or null, logged, when its items cannot make one. */
internal suspend fun MessageRepositoryImpl.attachmentPayloadOf(message: Message, recipientDids: List<String>, conversationType: ConversationType): AttachmentPayload? {
    val payload = outgoingAttachments.payloadOf(
        message.id,
        message.content,
        recipientDids,
        conversationType,
        timer = timerFor(message),
        viewOnce = message.viewOnce,
    )
    if (payload == null) Logger.e(TAG, "Attachment message has no descriptor to send")
    return payload
}

/**
 * The DIDComm envelope for a `delivered` receipt.
 *
 * Built by hand for the same reason [chatEnvelope] is: both pack variants re-parse whatever
 * string they are handed, so the `id` and `type` have to be ours explicitly. `body` is a JSON
 * object here rather than a string — the pack renders it to its JSON text and the Navia FFI
 * turns a body that parses as JSON back into an object on the wire (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 */
internal fun MessageRepositoryImpl.deliveredEnvelope(from: String, to: String, ids: List<String>): String = JSONObject().apply {
    // A fresh id: the receipt is its own message, and the ids it confirms live in the body.
    put(FIELD_ID, UUID.randomUUID().toString())
    put(FIELD_TYPE, DidCommTypes.DELIVERED)
    put(FIELD_FROM, from)
    put(FIELD_TO, JSONArray().put(to))
    put(FIELD_BODY, JSONObject().put(FIELD_IDS, JSONArray(ids)))
}.toString()

/**
 * The DID this device speaks as inside [conversation].
 *
 * A group conversation lists every member as a participant, so `isCurrentUser` is not what
 * picks ours out there — the member table is the only record of which group DID is ours.
 */
internal suspend fun MessageRepositoryImpl.ourDidIn(conversation: Conversation): String? = when (conversation.type) {
    ConversationType.GROUP -> groupRepository.getOurGroupDid(conversation.id)
    // Our participant there is a placeholder, not a DID: the mediator never hears of it
    ConversationType.NOTE_TO_SELF -> null
    else -> conversation.participants.firstOrNull { it.isCurrentUser }?.userId
}
