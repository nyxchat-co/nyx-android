package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.ui.chat.components.formatMessageDate
import com.nyx.nyxchat.ui.chat.components.formatMessageTime
import com.nyx.nyxchat.ui.platform.inAppScript
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * One rendered row of the chat list.
 *
 * The list is flattened ahead of rendering rather than emitted from nested loops, because
 * scroll-to-message needs a message id to resolve to exactly one `LazyColumn` index.
 *
 * Carried as a plain `List`: kotlinx-collections-immutable is not a dependency of this module.
 * The rows themselves are `@Immutable`, so each item still skips recomposition on its own.
 */
@Immutable
internal sealed interface ChatRow {
    /** Stable `LazyColumn` item key. */
    val key: String

    /**
     * A message bubble, holding the fields it draws rather than the domain [Message].
     *
     * `Message.attachments` is a `List`, which the Compose compiler cannot prove immutable, so a
     * row holding a `Message` infers as **unstable** — every visible bubble would recompose
     * whenever any single message changed status. Copying the drawn fields out keeps the
     * `@Immutable` above verifiable by the compiler instead of a promise, and keeps Compose
     * annotations out of `domain/`, which has none today.
     *
     * @param content the message text, or the caption of an attachment message, which may be
     *   blank.
     * @param time already formatted for display, so the work happens once per list rebuild rather
     *   than once per recomposition per row.
     * @param isOwn true when we sent this message, which puts it on the end edge in the accent
     *   bubble.
     * @param startsRun true when the message rendered directly above is not part of the same run (see [runPositions]).
     * @param joinsNext true when the message rendered directly below continues the same run.
     * @param media the message's attachment items as the bubble draws them (`docs/protocols/attachments.md`, "On the device"),
     *   or null for a text message.
     * @param quote what this message replies to, or null for a message that is not a reply.
     * @param preview the link preview under the text, or null; in a whistle thread only a domain card.
     * @param timed the disappearing-messages lifetime in seconds the message carries, which the time line marks with a timer icon and the duration; null for none.
     * @param viewOnce the placeholder a view-once photo or video is drawn as, or null for any other message. Such a row has no [media]: nothing of the item is drawn in the list.
     * @param edited the author replaced the text after sending it, which the time line marks with "edited".
     * @param pinned the message is pinned in the chat, which the time line marks with a pin.
     * @param scheduledAt when the message is to be sent, while it waits on this device; null for a message that is not scheduled. The bubble says so in place of its time and opens the scheduled message's menu.
     * @param mentions the members the text names whom the group's member table knows; a mention of anyone else is plain text.
     */
    data class MessageRow(
        val id: String,
        val senderId: String,
        val content: String,
        val time: String,
        val status: MessageStatus,
        val isOwn: Boolean,
        val startsRun: Boolean,
        val joinsNext: Boolean = false,
        val media: MediaSummary? = null,
        val quote: QuoteUi? = null,
        val preview: LinkPreviewUi? = null,
        val timed: Int? = null,
        val viewOnce: ViewOnceUi? = null,
        val edited: Boolean = false,
        val pinned: Boolean = false,
        val scheduledAt: Long? = null,
        val reminder: Reminder? = null,
        val mentions: List<Mention> = emptyList(),
    ) : ChatRow {
        // Prefixed: an inbound id is whatever the sender picked, and a bare id could spell the key
        // of a row the list draws itself, which a lazy list refuses.
        override val key: String get() = "msg_$id"
    }

    /**
     * The separator above a day's rows. [date] is the label [DateSeparator] words, with the year
     * when it is not this one; [timestamp] is a message time of that day, which the floating date
     * at the top of the list is read from and the row's key is made of.
     */
    data class DateRow(val date: String, val timestamp: Long) : ChatRow {
        // The label has no year in it, so the key is the day itself: two years of one date do not share a row
        override val key: String get() = "date_${dayOf(timestamp)}"
    }

    /**
     * A line about the chat itself, drawn between messages in time order. [line] is the code a
     * stored `SYSTEM` message holds, which each device words in its own language; null for a
     * message that holds plain text instead. [byOwn] is whether the change came from us.
     */
    data class SystemRow(val id: String, val content: String, val line: SystemLine? = null, val byOwn: Boolean = false) : ChatRow {
        override val key: String get() = "system_$id"
    }

    /**
     * The end-to-end encryption notice at the very top of a conversation. A row the list draws, not
     * a stored message, so it is in no conversation's history and no search finds it.
     */
    /** A call with this contact, drawn among the messages by its start time. A null [outcome] is one that cannot be said, of a group call. */
    data class CallRow(val id: String, val timestamp: Long, val media: CallMedia, val direction: CallDirection, val outcome: CallOutcome?, val durationMs: Long?) : ChatRow {
        override val key: String get() = "call_$id"
    }

    /** The line above the first message that was unread when the chat opened, "N new messages". */
    data class NewMessagesRow(val count: Int) : ChatRow {
        override val key: String get() = "new_messages"
    }

    /**
     * The notice that stands in place of the own messages that failed because the peer has no mark
     * yet (`docs/protocols/pay.md`): "You can reply when [name] writes to you". It sits where the
     * newest message would.
     */
    data class NeedsSubscriptionRow(val name: String) : ChatRow {
        override val key: String get() = "needs_subscription"
    }

    data object EncryptionNoticeRow : ChatRow {
        override val key: String get() = "encryption_notice"
    }
}

/**
 * The quote block of a reply, as the bubble draws it.
 *
 * @property targetId the id of the original, which a tap scrolls to.
 * @property senderId who sent the original, as a DID the screen turns into a name; blank when
 *   nothing is known of it.
 * @property isOwn the original is ours, which the block names "You".
 * @property kind what the original was.
 * @property text the original's text or caption, cut for the block; null for media without one.
 * @property available the original is stored on this device, so a tap has somewhere to scroll to.
 *   When it is not, the quote still shows what the sender's snippet said.
 */
@Immutable
internal data class QuoteUi(
    val targetId: String,
    val senderId: String,
    val isOwn: Boolean,
    val kind: ReplyKind,
    val text: String?,
    val available: Boolean,
) {
    /** Nothing to show of the original: no snippet, and no media kind to name. */
    val isUnavailable: Boolean get() = text == null && kind == ReplyKind.TEXT
}

/** Where a view-once photo or video stands for the one looking at the chat. */
internal enum class ViewOnceStage {
    /** Received and not opened yet: a tap opens the viewer. */
    TO_OPEN,

    /** Received and opened: the item is deleted and the row stays as a note of it. */
    OPENED,

    /** Sent by us: the sender is never told whether it was opened. */
    SENT,
}

/**
 * The placeholder of a view-once message.
 *
 * @property stage where the message stands.
 * @property attachmentId the item a tap opens, for [ViewOnceStage.TO_OPEN]; null otherwise.
 */
@Immutable
internal data class ViewOnceUi(val stage: ViewOnceStage, val attachmentId: String?)

/**
 * The placeholder [message] is drawn as when it is view-once; null for any other message. A received
 * item counts as opened once the viewer stamped it or its item was deleted.
 */
internal fun viewOnceOf(message: Message, isOwn: Boolean): ViewOnceUi? {
    if (!message.viewOnce) return null
    if (isOwn) return ViewOnceUi(ViewOnceStage.SENT, null)
    val item = message.attachments.firstOrNull()
    return if (item == null || message.viewedAt != null) {
        ViewOnceUi(ViewOnceStage.OPENED, null)
    } else {
        ViewOnceUi(ViewOnceStage.TO_OPEN, item.id)
    }
}

/**
 * The link preview card of a message, as the bubble draws it. The thumbnail is not here: the card
 * asks Coil for it by the message id ([com.nyx.nyxchat.domain.model.LinkPreviewImageRef]), so the
 * bytes never ride through the list.
 *
 * @property url the page, as the sender's text has it; a tap on the card opens it.
 * @property host the site, derived from [url] as written, never sent by the peer.
 * @property hasThumb the message has a thumbnail to ask for.
 * @property domainOnly the card of a whistle thread: only [host], built from the text, nothing fetched.
 */
@Immutable
internal data class LinkPreviewUi(
    val url: String,
    val title: String,
    val description: String?,
    val host: String,
    val hasThumb: Boolean,
    val domainOnly: Boolean = false,
) {
    // Fixed text only: the address and the page's words are what this app keeps out of logs
    override fun toString(): String = "LinkPreviewUi(hasThumb=$hasThumb)"
}

/**
 * The card of [message]'s link preview; null when it has none. In a whistle thread a stored preview
 * is never read: the card is the domain of the first link in the text, built locally.
 */
internal fun previewOf(message: Message, isWhistle: Boolean): LinkPreviewUi? {
    if (isWhistle) {
        val link = LinkDetector.links(message.content).firstOrNull() ?: return null
        return LinkPreviewUi(
            url = link.url,
            title = "",
            description = null,
            host = LinkDetector.hostOf(link.url),
            hasThumb = false,
            domainOnly = true,
        )
    }
    val preview = message.linkPreview ?: return null
    return LinkPreviewUi(
        url = preview.url,
        title = preview.title,
        description = preview.description,
        host = LinkDetector.hostOf(preview.url),
        hasThumb = preview.hasThumb,
    )
}

/**
 * What a message is quoted as: its first attachment's kind, text for a message with none. The wire
 * has no video kind, so a video reads as a file.
 */
internal fun replyKindOf(message: Message): ReplyKind = when (message.attachments.firstOrNull()?.kind) {
    null -> ReplyKind.TEXT
    AttachmentKind.IMAGE -> ReplyKind.IMAGE
    AttachmentKind.VOICE -> ReplyKind.VOICE
    AttachmentKind.VIDEO, AttachmentKind.FILE -> ReplyKind.FILE
}

/**
 * The quote of [reply]: the stored original when [byRef] has it, so a quote shows the message as it
 * is here, and otherwise the snippet the sender put on the wire. A quote names its original by
 * sender and id, since two senders may hold the same id, so a quote with no sender names nothing and
 * is never available. An original that is stored but older than the window ([olderQuoted], its local
 * id by reference) shows the snippet too, and can be tapped.
 */
internal fun quoteOf(reply: ReplyTo, byRef: Map<MessageRef, Message>, currentUserDid: String?, olderQuoted: Map<MessageRef, String> = emptyMap()): QuoteUi {
    val ref = MessageRef(reply.senderId, reply.id)
    val named = reply.senderId.isNotBlank()
    val original = if (named) byRef[ref] else null
    if (original == null) {
        val older = if (named) olderQuoted[ref] else null
        return QuoteUi(
            targetId = older ?: reply.id,
            senderId = reply.senderId,
            isOwn = isOwnMessage(reply.senderId, currentUserDid),
            kind = reply.kind,
            text = reply.text,
            available = older != null,
        )
    }
    return QuoteUi(
        targetId = original.id,
        senderId = original.senderId,
        isOwn = isOwnMessage(original.senderId, currentUserDid),
        kind = replyKindOf(original),
        text = original.content.takeIf { MessageText.hasText(it) }?.let(ReplyToCodec::snippetOf),
        available = true,
    )
}

/**
 * Flattens messages into the row order the reversed `LazyColumn` expects.
 *
 * Index 0 is the bottom of the screen, so the list runs newest-first: for each date group the
 * messages come first (newest to oldest) and the separator after them, which puts the separator
 * above its group once the layout is reversed. System lines are among the messages in time order,
 * and the encryption notice comes last, so it ends up pinned at the very top.
 *
 * @param messages the conversation's messages, oldest first.
 * @param currentUserDid our own DID *in this conversation* — a per-conversation pairwise DID, and
 *   the only thing `Message.senderId` can be compared against. Null while the conversation is
 *   still loading, in which case nothing is attributed to us rather than everything.
 * @param sendFailures why each attachment message of this process failed for good, by message id
 *   (`docs/protocols/attachments.md`), for the line under a failed bubble.
 * @param canExport whether the conversation lets received items out of the app: a direct
 *   or group conversation that has loaded, never a whistle thread.
 * @param isWhistle whether the conversation is a whistle thread, whose organisation images take one
 *   fixed tile shape and whose own items say what the gateway reported.
 * @param olderQuoted quoted originals that are stored but older than [messages], by reference to their local ids, whose quotes can be tapped.
 * @param now when the rows are built (epoch millis); a message whose lifetime ended by then is left
 *   out, so a row that is due does not show while the sweep that deletes it is still to run. Null
 *   leaves every message in.
 * @param pinnedIds the local ids of the messages pinned in the chat, which their time lines mark.
 * @param unreadAnchor the first message that was unread when the chat opened; a "new messages" line goes
 *   above it and a run of messages does not carry on across it. Null for none.
 * @param showsEncryptionNotice whether [messages] reach back to the start of the conversation, so
 *   the end-to-end encryption notice closes the list. While older messages are still to be loaded
 *   the top of the list is not the top of the conversation, and the notice is left out; it is there
 *   for an empty conversation too.
 * @param knownMemberDids the group DIDs the member table holds for the chat, members who left included;
 *   a mention of any other DID is drawn as plain text.
 * @param needsSubscriptionFrom the peer's name when nobody can pay for a message to it yet: our failed
 *   messages are left out and a [ChatRow.NeedsSubscriptionRow] stands in their place. Null for a chat that can send.
 * @param hasOlderMessages whether older messages are still to be loaded: a call older than every one of [messages] then waits for
 *   the page of its time.
 * @param locale the app's language, which the date separators are written in.
 */
internal fun buildChatRows(
    messages: List<Message>,
    currentUserDid: String?,
    sendFailures: Map<String, AttachmentSendFailure> = emptyMap(),
    canExport: Boolean = false,
    isWhistle: Boolean = false,
    olderQuoted: Map<MessageRef, String> = emptyMap(),
    showsEncryptionNotice: Boolean = false,
    now: Long? = null,
    calls: List<CallLogRow> = emptyList(),
    pinnedIds: Set<String> = emptySet(),
    unreadAnchor: UnreadAnchor? = null,
    knownMemberDids: Set<String> = emptySet(),
    needsSubscriptionFrom: String? = null,
    hasOlderMessages: Boolean = false,
    locale: Locale = Locale.getDefault().inAppScript(),
): List<ChatRow> {
    // A SYSTEM message that holds a code this build does not know is left out, not shown as its JSON
    val drawn = messages.filter {
        (it.type != MessageType.SYSTEM || it.content.isPlainSystemText() || SystemLineCodec.decode(it.content) != null) &&
            (now == null || it.expiresAt == null || it.expiresAt > now) &&
            !(needsSubscriptionFrom != null && it.status == MessageStatus.FAILED && isOwnMessage(it.senderId, currentUserDid))
    }
    val regularMessages = drawn.filter { it.type != MessageType.SYSTEM }
    // Built only when some message is a reply, so a chat without any pays nothing for it
    val byRef = if (regularMessages.any { it.replyTo != null }) regularMessages.associateBy { it.ref } else emptyMap()

    // System lines sit among the messages in time order, so each date group holds both
    val itemsByDate = drawn
        .reversed()
        .groupBy { message -> dayOf(message.timestamp) }
    // A call older than every message held belongs to a page that is not loaded yet
    val oldest = if (hasOlderMessages) messages.minOfOrNull { it.timestamp } else null
    val callsByDate = calls.filter { oldest == null || it.startedAtMs >= oldest }.groupBy { dayOf(it.startedAtMs) }
    val days = (itemsByDate.keys + callsByDate.keys).sortedDescending()

    val positions = runPositions(drawn.map { RunInput(it.senderId.takeIf { _ -> it.type != MessageType.SYSTEM }, it.timestamp) }).toMutableList()
    drawn.indexOfFirst { it.id == unreadAnchor?.messageId }.takeIf { it > 0 }?.let { at ->
        positions[at] = positions[at].copy(joinsPrevious = false)
        positions[at - 1] = positions[at - 1].copy(joinsNext = false)
    }
    val runs = drawn.zip(positions).associate { (message, position) -> message.id to position }

    return buildList {
        if (needsSubscriptionFrom != null) add(ChatRow.NeedsSubscriptionRow(needsSubscriptionFrom))
        days.forEach { day ->
            val itemsForDate = itemsByDate[day].orEmpty()
            val callsForDate = callsByDate[day].orEmpty()
            val dayTimestamp = itemsForDate.firstOrNull()?.timestamp ?: callsForDate.first().startedAtMs
            val dateString = formatMessageDate(dayTimestamp, locale)
            var pendingCalls = callsForDate.sortedByDescending { it.startedAtMs }
            itemsForDate.forEach { message ->
                // Calls newer than this message sit above it, so the day reads in time order
                pendingCalls.takeWhile { it.startedAtMs >= message.timestamp }.forEach { add(callRowOf(it)) }
                pendingCalls = pendingCalls.dropWhile { it.startedAtMs >= message.timestamp }
                if (message.type == MessageType.SYSTEM) {
                    add(systemRowOf(message, currentUserDid))
                    return@forEach
                }
                val isOwn = isOwnMessage(message.senderId, currentUserDid)
                val run = runs.getValue(message.id)
                add(
                    ChatRow.MessageRow(
                        id = message.id,
                        senderId = message.senderId,
                        content = message.content,
                        time = formatMessageTime(message.timestamp),
                        status = message.status,
                        isOwn = isOwn,
                        startsRun = !run.joinsPrevious,
                        joinsNext = run.joinsNext,
                        // A view-once message draws its placeholder and nothing of the item
                        media = if (message.viewOnce) null else mediaSummary(message, isOwn, sendFailures[message.id], canExport, isWhistle),
                        quote = message.replyTo?.let { quoteOf(it, byRef, currentUserDid, olderQuoted) },
                        preview = previewOf(message, isWhistle),
                        timed = message.ttlSecs.takeIf { !isWhistle },
                        viewOnce = viewOnceOf(message, isOwn),
                        edited = message.editedAt != null,
                        pinned = message.id in pinnedIds,
                        scheduledAt = message.scheduledAt.takeIf { message.status == MessageStatus.SCHEDULED },
                        reminder = message.reminder,
                        mentions = message.mentions.filter { it.did in knownMemberDids },
                    ),
                )
                // Above the message, which in this newest-first list is after it
                if (message.id == unreadAnchor?.messageId) add(ChatRow.NewMessagesRow(unreadAnchor.count))
            }
            pendingCalls.forEach { add(callRowOf(it)) }
            add(ChatRow.DateRow(dateString, dayTimestamp))
        }

        if (showsEncryptionNotice) add(ChatRow.EncryptionNoticeRow)
    }
}

private fun callRowOf(call: CallLogRow) = ChatRow.CallRow(call.callId, call.startedAtMs, call.media, call.direction, call.outcome.takeIf { call.outcomeKnown }, call.durationMs)

/** The calendar day of [timestamp] in the device's zone: what the messages under one separator share. */
internal fun dayOf(timestamp: Long): LocalDate = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate()

/** Whether a `SYSTEM` message's content is text rather than a code ([SystemLineCodec]). */
private fun String.isPlainSystemText(): Boolean = !startsWith("{")

private fun systemRowOf(message: Message, currentUserDid: String?): ChatRow.SystemRow {
    val line = SystemLineCodec.decode(message.content)
    // Nobody hands a member the group in their own name: that line is ours when the new admin is us
    val byDid = if (line is SystemLine.MemberChanged && line.event == SystemLine.MemberEvent.ADMIN) line.memberDid else line?.byDid
    val byOwn = byDid != null && isOwnMessage(byDid, currentUserDid)
    return ChatRow.SystemRow(message.id, message.content, line, byOwn)
}

/**
 * The items of an attachment message as its bubble draws them; null for a text message.
 *
 * @param failure why the message failed to send, when the transfer layer knows; carried only
 *   while the message is `FAILED`, since a resend that is under way has nothing to explain yet.
 * @param canExport whether the conversation lets received items out of the app.
 * @param isWhistle whether the message is in a whistle thread.
 */
internal fun mediaSummary(
    message: Message,
    isOwn: Boolean,
    failure: AttachmentSendFailure? = null,
    canExport: Boolean = false,
    isWhistle: Boolean = false,
): MediaSummary? {
    if (message.attachments.isEmpty()) return null
    return MediaSummary(
        items = message.attachments.map { it.toAttachmentUi(message.id, isOwn, message.status, canExport, isWhistle) },
        failure = failure?.takeIf { message.status == MessageStatus.FAILED },
    )
}

/**
 * Whether a message was sent by us.
 *
 * `senderId` is a DID, so the only correct comparison is against our own DID in this
 * conversation. Comparing it against `User.id` — a local `user_<timestamp>` — matches nothing and
 * silently classifies every message, ours included, as someone else's.
 */
internal fun isOwnMessage(senderId: String, currentUserDid: String?): Boolean = currentUserDid != null && senderId == currentUserDid

/** The ids of the message rows in [rows]. */
internal fun messageIdsOf(rows: List<ChatRow>): Set<String> = rows.filterIsInstance<ChatRow.MessageRow>().mapTo(HashSet()) { it.id }

/**
 * How many message rows from others in [rows] were not in [known], the ids on screen at the last
 * look. Null [known] means the list has not been seen yet, so everything in it is history.
 *
 * Arrivals are counted by id rather than by the newest row changing: a message that waited in the
 * mediator's queue is stamped with when it was sent and can land in the middle of the list, leaving
 * the newest row as it was.
 *
 * Only a row below the first visible one ([firstVisibleIndex], row 0 being the bottom) counts: an
 * arrival the user can already see, or one that landed above the screen in older history, is not
 * something the button needs to point at.
 */
internal fun countArrivals(rows: List<ChatRow>, known: Set<String>?, firstVisibleIndex: Int = Int.MAX_VALUE): Int {
    if (known == null) return 0
    return rows.withIndex().count { (index, row) ->
        row is ChatRow.MessageRow && !row.isOwn && row.id !in known && index < firstVisibleIndex
    }
}

/** Whether a received bubble draws its sender's name: the first bubble of a run in a group, where the side of the screen does not say who spoke. */
internal fun showsSenderName(isGroup: Boolean, startsRun: Boolean): Boolean = isGroup && startsRun
