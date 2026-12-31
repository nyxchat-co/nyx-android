package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.domain.control.SystemLineCodec
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The flattening and grouping behind the chat list.
 *
 * Worth its own tests because the ordering is doubly inverted — the list is built newest-first and
 * then drawn bottom-up — which makes "the row above this one" the *next* element, not the previous
 * one. Getting that backwards puts the avatar on the last message of a run instead of the first,
 * and nothing else in the app would notice.
 */
// Robolectric for Android's org.json, which reads the code a system line holds
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ChatRowsTest {

    // isOwnMessage

    @Test
    fun `a message sent under our own DID is ours`() {
        assertTrue(isOwnMessage(senderId = OWN_DID, currentUserDid = OWN_DID))
    }

    @Test
    fun `a message from another DID is not ours`() {
        assertFalse(isOwnMessage(senderId = ALICE_DID, currentUserDid = OWN_DID))
    }

    @Test
    fun `nothing is ours while our own DID is unknown`() {
        // Better to attribute nothing than to claim every message, which is what comparing a DID
        // against the local `user_<timestamp>` id would do.
        assertFalse(isOwnMessage(senderId = OWN_DID, currentUserDid = null))
    }

    // buildChatRows

    @Test
    fun `a call sits among the messages by its start time`() {
        val call = CallLogRow("call1", "c1", "Ana", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, startedAtMs = 1_500L, durationMs = null, canCall = true)

        val rows = buildChatRows(
            messages = listOf(
                message(id = "older", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "newer", senderId = ALICE_DID, timestamp = 2_000L),
            ),
            currentUserDid = OWN_DID,
            calls = listOf(call),
        )

        assertEquals(listOf("msg_newer", "call_call1", "msg_older"), rows.filter { it !is ChatRow.DateRow }.map { it.key })
    }

    @Test
    fun `a call older than the oldest message held waits for its page`() {
        fun call(id: String, at: Long) = CallLogRow(id, "c1", "Ana", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, startedAtMs = at, durationMs = null, canCall = true)
        val calls = listOf(call("older", 1_000L), call("newer", 3_000L))
        val held = listOf(message(id = "held", senderId = ALICE_DID, timestamp = 2_000L))
        val keys = { hasOlder: Boolean -> buildChatRows(held, OWN_DID, calls = calls, hasOlderMessages = hasOlder).filter { it !is ChatRow.DateRow }.map { it.key } }

        assertEquals(listOf("call_newer", "msg_held"), keys(true))
        assertEquals(listOf("call_newer", "msg_held", "call_older"), keys(false))
    }

    @Test
    fun `a message drops out of the rows once its time has passed, with no other change`() {
        val waiting = message(id = "wait", senderId = OWN_DID, timestamp = 1_000L).copy(expiresAt = 5_000L)
        val keys = { now: Long -> buildChatRows(listOf(waiting), OWN_DID, now = now).filter { it !is ChatRow.DateRow }.map { it.key } }

        assertEquals(listOf("msg_wait"), keys(4_999L))
        assertEquals(emptyList<String>(), keys(5_000L))
    }

    @Test
    fun `a mention of a DID the member table does not know is plain text`() {
        val known = Mention(0, 4, ALICE_DID)
        val stranger = Mention(5, 4, "did:key:zStranger")
        val named = message(id = "m", senderId = ALICE_DID, timestamp = 1_000L, content = "@Ann @Zed").copy(mentions = listOf(known, stranger))

        val rows = buildChatRows(listOf(named), OWN_DID, knownMemberDids = setOf(ALICE_DID))

        assertEquals(listOf(known), rows.filterIsInstance<ChatRow.MessageRow>().single().mentions)
    }

    @Test
    fun `rows run newest first so index zero is the bottom of a reversed list`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "oldest", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "newest", senderId = ALICE_DID, timestamp = 2_000L),
            ),
            currentUserDid = OWN_DID,
        )

        assertEquals(listOf("newest", "oldest"), rows.messageIds())
    }

    @Test
    fun `a message is marked edited once its text was replaced`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "plain", senderId = OWN_DID, timestamp = 1_000L),
                message(id = "changed", senderId = OWN_DID, timestamp = 2_000L).copy(editedAt = 5L),
            ),
            currentUserDid = OWN_DID,
        )

        assertFalse(rows.row("plain").edited)
        assertTrue(rows.row("changed").edited)
    }

    @Test
    fun `a scheduled message carries its time and a sent one does not`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "sent", senderId = OWN_DID, timestamp = 1_000L),
                message(id = "later", senderId = OWN_DID, timestamp = 9_000L, status = MessageStatus.SCHEDULED).copy(scheduledAt = 9_000L),
            ),
            currentUserDid = OWN_DID,
        )

        assertEquals(null, rows.row("sent").scheduledAt)
        assertEquals(9_000L, rows.row("later").scheduledAt)
        // ...and it is the newest row, at the bottom
        assertEquals(listOf("later", "sent"), rows.messageIds())
    }

    @Test
    fun `only the first bubble of a group run draws its sender's name`() {
        listOf(
            Triple(true, true, true),
            Triple(true, false, false),
            Triple(false, true, false),
            Triple(false, false, false),
        ).forEach { (isGroup, startsRun, expected) ->
            assertEquals("group=$isGroup startsRun=$startsRun", expected, showsSenderName(isGroup, startsRun))
        }
    }

    @Test
    fun `only the first message of a run opens it`() {
        // Displayed top to bottom: alice, alice, us. Alice's burst is one turn.
        val rows = buildChatRows(
            messages = listOf(
                message(id = "a1", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "a2", senderId = ALICE_DID, timestamp = 2_000L),
                message(id = "mine", senderId = OWN_DID, timestamp = 3_000L),
            ),
            currentUserDid = OWN_DID,
        )

        assertTrue("a1 gets the wide gap above it", rows.row("a1").startsRun)
        assertFalse("a2 stays tight under a1", rows.row("a2").startsRun)
    }

    @Test
    fun `a sender who speaks again after an interruption opens a second run`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "a1", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "mine", senderId = OWN_DID, timestamp = 2_000L),
                message(id = "a2", senderId = ALICE_DID, timestamp = 3_000L),
            ),
            currentUserDid = OWN_DID,
        )

        assertTrue(rows.row("a1").startsRun)
        assertTrue("Alice opens a new run after we cut in", rows.row("a2").startsRun)
    }

    @Test
    fun `nothing is attributed to us while our own DID is unknown`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "mine", senderId = OWN_DID, timestamp = 1_000L)),
            currentUserDid = null,
        )

        assertFalse(rows.row("mine").isOwn)
    }

    @Test
    fun `each date group is closed by its own separator`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "old", senderId = ALICE_DID, timestamp = DAYS_AGO_3),
                message(id = "recent", senderId = ALICE_DID, timestamp = System.currentTimeMillis()),
            ),
            currentUserDid = OWN_DID,
        )

        val dateRows = rows.filterIsInstance<ChatRow.DateRow>()
        assertEquals(2, dateRows.size)
        // A separator follows its group in build order, which puts it above the group on screen.
        assertTrue(rows.indexOf(dateRows[0]) > rows.indexOfFirst { it is ChatRow.MessageRow && it.id == "recent" })
    }

    @Test
    fun `the same date a year apart is two groups, each separator stamped within its own day`() {
        val zone = java.time.ZoneId.systemDefault()
        fun at(year: Int) = java.time.LocalDateTime.of(year, 11, 18, 12, 0).atZone(zone).toInstant().toEpochMilli()
        val rows = buildChatRows(
            messages = listOf(
                message(id = "last-year", senderId = ALICE_DID, timestamp = at(2025)),
                message(id = "this-year", senderId = ALICE_DID, timestamp = at(2026)),
            ),
            currentUserDid = OWN_DID,
        )

        val dateRows = rows.filterIsInstance<ChatRow.DateRow>()
        assertEquals(2, dateRows.size)
        assertEquals(2, dateRows.map { it.key }.distinct().size)
        assertEquals(setOf(at(2025), at(2026)), dateRows.map { it.timestamp }.toSet())
        assertTrue("the older year says its year", dateRows.any { it.date.contains("2025") })
    }

    @Test
    fun `system lines sit among the messages in time order`() {
        val timerLine = SystemLineCodec.timerContent(3_600, ALICE_DID)
        val rows = buildChatRows(
            messages = listOf(
                message(id = "before", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "line", senderId = "", type = MessageType.SYSTEM, timestamp = 2_000L, content = timerLine),
                message(id = "after", senderId = ALICE_DID, timestamp = 3_000L),
            ),
            currentUserDid = OWN_DID,
        )

        // Newest first, so the line is between the two messages once the layout flips
        val order = rows.filter { it !is ChatRow.DateRow }.map { (it as? ChatRow.MessageRow)?.id ?: (it as ChatRow.SystemRow).id }
        assertEquals(listOf("after", "line", "before"), order)
        // And a system line is never rendered as somebody's bubble
        assertEquals(listOf("after", "before"), rows.messageIds())
        val row = rows.filterIsInstance<ChatRow.SystemRow>().single()
        assertEquals(SystemLine.TimerChanged(3_600, ALICE_DID), row.line)
        assertFalse(row.byOwn)
    }

    @Test
    fun `a system line from us says so`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "line", senderId = "", type = MessageType.SYSTEM, timestamp = 2_000L, content = SystemLineCodec.timerContent(0, OWN_DID))),
            currentUserDid = OWN_DID,
        )

        assertTrue(rows.filterIsInstance<ChatRow.SystemRow>().single().byOwn)
    }

    @Test
    fun `a member line is a system row and is ours only when we removed the member`() {
        // content, byOwn
        listOf(
            SystemLineCodec.memberContent(SystemLine.MemberEvent.JOINED, ALICE_DID, null) to false,
            SystemLineCodec.memberContent(SystemLine.MemberEvent.LEFT, ALICE_DID, null) to false,
            SystemLineCodec.memberContent(SystemLine.MemberEvent.REMOVED, ALICE_DID, OWN_DID) to true,
            SystemLineCodec.memberContent(SystemLine.MemberEvent.REMOVED, OWN_DID, ALICE_DID) to false,
        ).forEach { (content, byOwn) ->
            val rows = buildChatRows(
                messages = listOf(message(id = "line", senderId = "", type = MessageType.SYSTEM, timestamp = 2_000L, content = content)),
                currentUserDid = OWN_DID,
            )

            val row = rows.filterIsInstance<ChatRow.SystemRow>().single()
            assertTrue(content, row.line is SystemLine.MemberChanged)
            assertEquals(content, byOwn, row.byOwn)
        }
    }

    @Test
    fun `a member line with an event this build does not know is left out`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "line", senderId = "", type = MessageType.SYSTEM, timestamp = 1_000L, content = """{"k":"member","ev":"promoted","did":"$ALICE_DID"}""")),
            currentUserDid = OWN_DID,
        )

        assertTrue(rows.filterIsInstance<ChatRow.SystemRow>().isEmpty())
    }

    @Test
    fun `a system line ends the run of the sender above it`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "one", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "line", senderId = "", type = MessageType.SYSTEM, timestamp = 2_000L, content = SystemLineCodec.timerContent(60, null)),
                message(id = "two", senderId = ALICE_DID, timestamp = 3_000L),
            ),
            currentUserDid = OWN_DID,
        )

        assertTrue(rows.filterIsInstance<ChatRow.MessageRow>().single { it.id == "two" }.startsRun)
    }

    @Test
    fun `a system message with a code this build does not know is left out`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "unknown", senderId = "", type = MessageType.SYSTEM, timestamp = 1_000L, content = "{\"k\":\"from-the-future\"}"),
                message(id = "plain", senderId = "", type = MessageType.SYSTEM, timestamp = 2_000L, content = "A plain line"),
            ),
            currentUserDid = OWN_DID,
        )

        assertEquals(listOf("plain"), rows.filterIsInstance<ChatRow.SystemRow>().map { it.id })
    }

    @Test
    fun `the encryption notice is the topmost row of a conversation that is loaded to its start`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "system", senderId = "", type = MessageType.SYSTEM, timestamp = 1L),
                message(id = "chat", senderId = ALICE_DID, timestamp = 2_000L),
            ),
            currentUserDid = OWN_DID,
            showsEncryptionNotice = true,
        )

        // Last in build order is topmost once the layout flips, past even a system message
        assertEquals(ChatRow.EncryptionNoticeRow, rows.last())
        assertEquals("one notice", 1, rows.count { it is ChatRow.EncryptionNoticeRow })
        // It is a row of the list, not a message: nothing in it can be replied to or counted as an arrival
        assertEquals(listOf("chat"), rows.messageIds())
    }

    @Test
    fun `the encryption notice opens an empty conversation and waits while older messages are still to be loaded`() {
        val empty = buildChatRows(messages = emptyList(), currentUserDid = OWN_DID, showsEncryptionNotice = true)
        val loading = buildChatRows(
            messages = listOf(message(id = "chat", senderId = ALICE_DID, timestamp = 2_000L)),
            currentUserDid = OWN_DID,
            showsEncryptionNotice = false,
        )

        assertEquals("empty", listOf<ChatRow>(ChatRow.EncryptionNoticeRow), empty)
        assertTrue("still loading", loading.none { it is ChatRow.EncryptionNoticeRow })
    }

    @Test
    fun `no message id a peer picks can take the key of a row the list draws itself`() {
        // Given - a peer's id is any 1-128 printable ASCII characters, so it can spell a fixed key
        val rows = buildChatRows(
            messages = listOf(
                message(id = "encryption_notice", senderId = ALICE_DID, timestamp = 1_000L),
                message(id = "date___today__", senderId = ALICE_DID, timestamp = 2_000L),
                message(id = "loading-older", senderId = ALICE_DID, timestamp = 3_000L),
                message(id = "system_encryption_notice", senderId = ALICE_DID, timestamp = 4_000L),
            ),
            currentUserDid = OWN_DID,
            showsEncryptionNotice = true,
        )

        // Then - a lazy list throws on a repeated key, so every key must differ
        val keys = rows.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(ChatRow.EncryptionNoticeRow.key in keys)
        assertTrue("loading-older" !in keys)
    }

    @Test
    fun `an empty conversation produces no rows`() {
        assertTrue(buildChatRows(messages = emptyList(), currentUserDid = OWN_DID).isEmpty())
    }

    // Media summary

    @Test
    fun `a text message carries no media`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "text", senderId = ALICE_DID, timestamp = 1_000L)),
            currentUserDid = OWN_DID,
        )

        assertNull(rows.row("text").media)
    }

    @Test
    fun `an attachment message carries its items in item order, mapped for its side`() {
        val rows = buildChatRows(
            messages = listOf(
                message(
                    id = "album",
                    senderId = ALICE_DID,
                    timestamp = 1_000L,
                    type = MessageType.IMAGE,
                    attachments = listOf(
                        attachment(id = "first", index = 0, kind = AttachmentKind.IMAGE, state = TransferState.REMOTE),
                        attachment(id = "second", index = 1, kind = AttachmentKind.FILE, state = TransferState.AVAILABLE),
                    ),
                ),
                message(
                    id = "mine",
                    senderId = OWN_DID,
                    timestamp = 2_000L,
                    type = MessageType.FILE,
                    status = MessageStatus.SENDING,
                    attachments = listOf(attachment(id = "sent", index = 0, kind = AttachmentKind.FILE, state = TransferState.UPLOADING)),
                ),
            ),
            currentUserDid = OWN_DID,
        )

        val album = rows.row("album").media!!
        assertEquals(listOf("first", "second"), album.items.map { it.id })
        assertEquals(listOf(AttachmentKind.IMAGE, AttachmentKind.FILE), album.items.map { it.kind })
        assertTrue("the receiver may download the remote image", AttachmentAction.DOWNLOAD in album.items[0].actions)
        assertFalse("nothing of the receiver's can be cancelled", album.canCancel)
        assertEquals("album", album.items[0].messageId)

        val mine = rows.row("mine").media!!
        assertTrue("our own upload can be cancelled while the message is sending", mine.canCancel)
        assertTrue(mine.items.single().isOwn)
    }

    @Test
    fun `a sent attachment message offers no Cancel, since its descriptor has left`() {
        val rows = buildChatRows(
            messages = listOf(
                message(
                    id = "sent",
                    senderId = OWN_DID,
                    timestamp = 1_000L,
                    type = MessageType.FILE,
                    status = MessageStatus.SENT,
                    attachments = listOf(attachment(id = "uploaded", index = 0, kind = AttachmentKind.FILE, state = TransferState.UPLOADED)),
                ),
                message(
                    id = "delivered",
                    senderId = OWN_DID,
                    timestamp = 2_000L,
                    type = MessageType.IMAGE,
                    status = MessageStatus.DELIVERED,
                    attachments = listOf(attachment(id = "picture", index = 0, kind = AttachmentKind.IMAGE, state = TransferState.UPLOADED)),
                ),
            ),
            currentUserDid = OWN_DID,
        )

        listOf("sent", "delivered").forEach { id ->
            val media = rows.row(id).media!!
            assertFalse(id, media.canCancel)
            assertFalse(id, AttachmentAction.CANCEL in media.items.single().actions)
        }
    }

    @Test
    fun `a failed attachment message carries the reason the transfer layer knows, and a sending one none`() {
        val rows = buildChatRows(
            messages = listOf(
                message(
                    id = "failed",
                    senderId = OWN_DID,
                    timestamp = 1_000L,
                    type = MessageType.FILE,
                    status = MessageStatus.FAILED,
                    attachments = listOf(attachment(id = "a", index = 0, kind = AttachmentKind.FILE, state = TransferState.FAILED)),
                ),
                message(
                    id = "resent",
                    senderId = OWN_DID,
                    timestamp = 2_000L,
                    type = MessageType.FILE,
                    status = MessageStatus.SENDING,
                    attachments = listOf(attachment(id = "b", index = 0, kind = AttachmentKind.FILE, state = TransferState.UPLOADING)),
                ),
                message(
                    id = "unexplained",
                    senderId = OWN_DID,
                    timestamp = 3_000L,
                    type = MessageType.FILE,
                    status = MessageStatus.FAILED,
                    attachments = listOf(attachment(id = "c", index = 0, kind = AttachmentKind.FILE, state = TransferState.FAILED)),
                ),
            ),
            currentUserDid = OWN_DID,
            sendFailures = mapOf("failed" to AttachmentSendFailure.DAILY_LIMIT, "resent" to AttachmentSendFailure.TOO_LARGE),
        )

        val failed = rows.row("failed").media!!
        assertEquals(AttachmentSendFailure.DAILY_LIMIT, failed.failure)
        assertTrue("a failed message can still be cancelled", failed.canCancel)
        assertNull("a resend under way has nothing to explain yet", rows.row("resent").media!!.failure)
        assertNull("a reason this process never recorded", rows.row("unexplained").media!!.failure)
    }

    @Test
    fun `received items offer their export only where the conversation lets them out`() {
        val messages = listOf(
            message(
                id = "file",
                senderId = ALICE_DID,
                timestamp = 1_000L,
                type = MessageType.FILE,
                attachments = listOf(attachment(id = "doc", index = 0, kind = AttachmentKind.FILE, state = TransferState.AVAILABLE)),
            ),
        )

        val direct = buildChatRows(messages, currentUserDid = OWN_DID, canExport = true)
        val whistle = buildChatRows(messages, currentUserDid = OWN_DID, canExport = false)

        assertTrue(AttachmentAction.EXPORT in direct.row("file").media!!.items.single().actions)
        assertFalse(AttachmentAction.EXPORT in whistle.row("file").media!!.items.single().actions)
    }

    @Test
    fun `a caption travels as the row's content beside its media`() {
        val rows = buildChatRows(
            messages = listOf(
                message(
                    id = "captioned",
                    senderId = ALICE_DID,
                    timestamp = 1_000L,
                    type = MessageType.IMAGE,
                    attachments = listOf(attachment(id = "first", index = 0, kind = AttachmentKind.IMAGE, state = TransferState.AVAILABLE)),
                ),
            ),
            currentUserDid = OWN_DID,
        )

        val row = rows.row("captioned")
        assertEquals("Message body", row.content)
        assertEquals(1, row.media!!.items.size)
    }

    // replies

    @Test
    fun `a reply quotes the stored original, not the snippet the sender attached`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "orig", senderId = ALICE_DID, timestamp = 1_000L, content = "what is stored here"),
                message(
                    id = "reply",
                    senderId = OWN_DID,
                    timestamp = 2_000L,
                    replyTo = ReplyTo(id = "orig", senderId = ALICE_DID, kind = ReplyKind.TEXT, text = "what the wire said"),
                ),
            ),
            currentUserDid = OWN_DID,
        )

        val quote = rows.row("reply").quote!!
        assertEquals("orig", quote.targetId)
        assertEquals(ALICE_DID, quote.senderId)
        assertFalse(quote.isOwn)
        assertEquals("what is stored here", quote.text)
        assertTrue(quote.available)
        assertNull(rows.row("orig").quote)
    }

    @Test
    fun `a quote of our own message is ours, and a media original is quoted by its kind`() {
        val rows = buildChatRows(
            messages = listOf(
                message(
                    id = "voice",
                    senderId = OWN_DID,
                    timestamp = 1_000L,
                    content = "",
                    attachments = listOf(attachment(id = "v", index = 0, kind = AttachmentKind.VOICE, state = TransferState.AVAILABLE)),
                ),
                message(id = "reply", senderId = ALICE_DID, timestamp = 2_000L, replyTo = ReplyTo("voice", OWN_DID, ReplyKind.VOICE)),
            ),
            currentUserDid = OWN_DID,
        )

        val quote = rows.row("reply").quote!!
        assertTrue(quote.isOwn)
        assertEquals(ReplyKind.VOICE, quote.kind)
        assertNull(quote.text)
        assertFalse(quote.isUnavailable)
    }

    @Test
    fun `an original that is not stored falls back to the wire snippet and is not tappable`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "reply", senderId = ALICE_DID, timestamp = 2_000L, replyTo = ReplyTo("gone", ALICE_DID, ReplyKind.TEXT, "the old text")),
            ),
            currentUserDid = OWN_DID,
        )

        val quote = rows.row("reply").quote!!
        assertEquals("the old text", quote.text)
        assertFalse(quote.available)
        assertFalse(quote.isUnavailable)
    }

    @Test
    fun `an original older than the window is tappable, a deleted one is not`() {
        val messages = listOf(
            message(id = "to-old", senderId = ALICE_DID, timestamp = 2_000L, replyTo = ReplyTo("old-wire", ALICE_DID, ReplyKind.TEXT, "older text")),
            message(id = "to-deleted", senderId = ALICE_DID, timestamp = 3_000L, replyTo = ReplyTo("deleted", ALICE_DID, ReplyKind.TEXT, "deleted text")),
        )

        val rows = buildChatRows(messages = messages, currentUserDid = OWN_DID, olderQuoted = mapOf(MessageRef(ALICE_DID, "old-wire") to "old-local"))

        val old = rows.row("to-old").quote!!
        assertTrue(old.available)
        assertEquals("old-local", old.targetId)
        assertEquals("older text", old.text)
        assertFalse(rows.row("to-deleted").quote!!.available)
    }

    @Test
    fun `a reply to a deleted original quotes it as unavailable, with nothing of what it held`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "reply", senderId = OWN_DID, timestamp = 2_000L, replyTo = ReplyTo("orig", ALICE_DID, ReplyKind.TEXT)),
            ),
            currentUserDid = OWN_DID,
        )

        val quote = rows.row("reply").quote!!
        assertNull(quote.text)
        assertFalse(quote.available)
        assertTrue(quote.isUnavailable)
    }

    @Test
    fun `two senders holding the same wire id are quoted each as their own message`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "a-local", wireId = "W", senderId = ALICE_DID, timestamp = 1_000L, content = "from Alice"),
                message(id = "b-local", wireId = "W", senderId = BOB_DID, timestamp = 2_000L, content = "from Bob"),
                message(id = "quotes-b", senderId = OWN_DID, timestamp = 3_000L, replyTo = ReplyTo("W", BOB_DID, ReplyKind.TEXT, "wire snippet")),
                message(id = "quotes-a", senderId = OWN_DID, timestamp = 4_000L, replyTo = ReplyTo("W", ALICE_DID, ReplyKind.TEXT, "wire snippet")),
            ),
            currentUserDid = OWN_DID,
        )

        val ofBob = rows.row("quotes-b").quote!!
        assertEquals("b-local", ofBob.targetId)
        assertEquals("from Bob", ofBob.text)
        assertEquals(BOB_DID, ofBob.senderId)
        assertTrue(ofBob.available)
        val ofAlice = rows.row("quotes-a").quote!!
        assertEquals("a-local", ofAlice.targetId)
        assertEquals("from Alice", ofAlice.text)
        assertTrue(ofAlice.available)
    }

    @Test
    fun `a quote naming the DID our message travelled under finds it after the message was refiled under a new DID`() {
        // Our message was sent from the group DID we left and refiled under the one we joined again
        // with; the replies quote it by the old DID, which is what the other members hold it under
        val rows = buildChatRows(
            messages = listOf(
                message(id = "ours", senderId = OWN_DID, wireSenderId = ALICE_DID, timestamp = 1_000L, content = "from before"),
                message(id = "quotes-ours", senderId = BOB_DID, timestamp = 2_000L, replyTo = ReplyTo("ours", ALICE_DID, ReplyKind.TEXT, "wire snippet")),
                message(id = "quotes-new-did", senderId = BOB_DID, timestamp = 3_000L, replyTo = ReplyTo("ours", OWN_DID, ReplyKind.TEXT, "wire snippet")),
            ),
            currentUserDid = OWN_DID,
        )

        val found = rows.row("quotes-ours").quote!!
        assertEquals("ours", found.targetId)
        assertEquals("from before", found.text)
        assertTrue(found.isOwn)
        assertTrue(found.available)
        // The new DID names no message that travelled under it, so that quote shows the snippet
        val missed = rows.row("quotes-new-did").quote!!
        assertEquals("wire snippet", missed.text)
        assertFalse(missed.available)
    }

    @Test
    fun `a quote whose sender holds no such message does not fall to another sender's message with that wire id`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "a-local", wireId = "W", senderId = ALICE_DID, timestamp = 1_000L, content = "from Alice"),
                message(id = "quotes", senderId = OWN_DID, timestamp = 2_000L, replyTo = ReplyTo("W", BOB_DID, ReplyKind.TEXT, "Bob's snippet")),
            ),
            currentUserDid = OWN_DID,
        )

        val quote = rows.row("quotes").quote!!
        assertEquals("Bob's snippet", quote.text)
        assertFalse(quote.available)
    }

    @Test
    fun `a quote with a blank sender is never available, and shows the wire snippet`() {
        val rows = buildChatRows(
            messages = listOf(
                message(id = "a-local", wireId = "W", senderId = ALICE_DID, timestamp = 1_000L, content = "from Alice"),
                message(id = "quotes", senderId = OWN_DID, timestamp = 2_000L, replyTo = ReplyTo("W", "", ReplyKind.TEXT, "wire snippet")),
            ),
            currentUserDid = OWN_DID,
            olderQuoted = mapOf(MessageRef("", "W") to "somewhere"),
        )

        val quote = rows.row("quotes").quote!!
        assertEquals("wire snippet", quote.text)
        assertFalse(quote.available)
    }

    @Test
    fun `an older original is told apart by sender when two senders share a wire id`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "quotes", senderId = OWN_DID, timestamp = 2_000L, replyTo = ReplyTo("W", BOB_DID, ReplyKind.TEXT, "snippet"))),
            currentUserDid = OWN_DID,
            olderQuoted = mapOf(MessageRef(ALICE_DID, "W") to "a-local", MessageRef(BOB_DID, "W") to "b-local"),
        )

        val quote = rows.row("quotes").quote!!
        assertTrue(quote.available)
        assertEquals("b-local", quote.targetId)
    }

    @Test
    fun `a missing original with no snippet is unavailable`() {
        val rows = buildChatRows(
            messages = listOf(message(id = "reply", senderId = ALICE_DID, timestamp = 2_000L, replyTo = ReplyTo("gone", ALICE_DID, ReplyKind.TEXT))),
            currentUserDid = OWN_DID,
        )

        assertTrue(rows.row("reply").quote!!.isUnavailable)
    }

    @Test
    fun `a video is quoted as a file, as the wire has no video kind`() {
        val video = message(
            id = "video",
            senderId = ALICE_DID,
            timestamp = 1_000L,
            attachments = listOf(attachment(id = "v", index = 0, kind = AttachmentKind.VIDEO, state = TransferState.AVAILABLE)),
        )

        assertEquals(ReplyKind.FILE, replyKindOf(video))
    }

    // arrivals

    @Test
    fun `a message that lands in the middle of the list is an arrival though the newest row is the same`() {
        val before = buildChatRows(
            listOf(message("a", ALICE_DID, 1_000L), message("c", ALICE_DID, 3_000L)),
            currentUserDid = OWN_DID,
        )
        // A message that waited in the mediator's queue is stamped with when it was sent
        val after = buildChatRows(
            listOf(message("a", ALICE_DID, 1_000L), message("b", ALICE_DID, 2_000L), message("c", ALICE_DID, 3_000L)),
            currentUserDid = OWN_DID,
        )

        assertEquals("c", after.messageIds().first())
        assertEquals(1, countArrivals(after, messageIdsOf(before)))
    }

    @Test
    fun `the first look at the list counts nothing, and our own messages are never arrivals`() {
        val rows = buildChatRows(
            listOf(message("a", ALICE_DID, 1_000L), message("mine", OWN_DID, 2_000L)),
            currentUserDid = OWN_DID,
        )

        assertEquals(0, countArrivals(rows, known = null))
        assertEquals(1, countArrivals(rows, known = emptySet()))
        assertEquals(0, countArrivals(rows, messageIdsOf(rows)))
    }

    @Test
    fun `only an arrival below the first visible row is counted`() {
        val before = buildChatRows(listOf(message("a", ALICE_DID, 1_000L), message("b", ALICE_DID, 3_000L)), currentUserDid = OWN_DID)
        val after = buildChatRows(
            listOf(
                message("a", ALICE_DID, 1_000L),
                message("old", ALICE_DID, 2_000L),
                message("b", ALICE_DID, 3_000L),
                message("new", ALICE_DID, 4_000L),
            ),
            currentUserDid = OWN_DID,
        )
        val known = messageIdsOf(before)
        val newIndex = after.indexOfFirst { it is ChatRow.MessageRow && it.id == "new" }
        val oldIndex = after.indexOfFirst { it is ChatRow.MessageRow && it.id == "old" }

        // The newest is off the bottom of the screen and the older one is above it
        assertEquals(1, countArrivals(after, known, firstVisibleIndex = newIndex + 1))
        assertEquals(2, countArrivals(after, known, firstVisibleIndex = oldIndex + 1))
        // The row the user is looking at is not an arrival they have missed
        assertEquals(0, countArrivals(after, known, firstVisibleIndex = newIndex))
    }

    @Test
    fun `a delayed message lands in its sent order, ahead of one that arrived earlier`() {
        val state = ChatUiState(
            messages = listOf(
                message("arrived-first", ALICE_DID, timestamp = 3_000L),
                message("delayed", ALICE_DID, timestamp = 1_000L),
            ),
        )

        assertEquals(listOf("delayed", "arrived-first"), state.sortedMessages.map { it.id })
    }

    // disappearing messages and view once

    @Test
    fun `should mark a message that carries a lifetime as timed, except in a whistle thread`() {
        val messages = listOf(
            message("plain", ALICE_DID, DAYS_AGO_3),
            message("timed", ALICE_DID, DAYS_AGO_3 + 1, ttlSecs = 3_600),
        )

        val rows = buildChatRows(messages, OWN_DID)
        assertNull(rows.row("plain").timed)
        assertEquals(3_600, rows.row("timed").timed)
        assertNull(buildChatRows(messages, OWN_DID, isWhistle = true).row("timed").timed)
    }

    @Test
    fun `should leave out a message whose lifetime ended by the time the rows are built`() {
        val messages = listOf(
            message("gone", ALICE_DID, DAYS_AGO_3, ttlSecs = 60, expiresAt = 5_000L),
            message("running", ALICE_DID, DAYS_AGO_3 + 1, ttlSecs = 60, expiresAt = 20_000L),
            message("unstarted", ALICE_DID, DAYS_AGO_3 + 2, ttlSecs = 60),
        )

        assertEquals(listOf("unstarted", "running"), buildChatRows(messages, OWN_DID, now = 10_000L).messageIds())
        assertEquals(listOf("unstarted", "running", "gone"), buildChatRows(messages, OWN_DID).messageIds())
    }

    @Test
    fun `should draw a received view-once photo as a placeholder with its item to open and no tile`() {
        val rows = buildChatRows(
            listOf(message("once", ALICE_DID, DAYS_AGO_3, type = MessageType.IMAGE, content = "", attachments = listOf(attachment("item-1", 0, AttachmentKind.IMAGE, TransferState.AVAILABLE)), viewOnce = true)),
            OWN_DID,
            canExport = true,
        )

        val row = rows.row("once")
        assertNull(row.media)
        assertEquals(ViewOnceUi(ViewOnceStage.TO_OPEN, "item-1"), row.viewOnce)
    }

    @Test
    fun `should draw a received view-once photo as opened once it was viewed or its item is deleted`() {
        val withItem = message("viewed", ALICE_DID, DAYS_AGO_3, type = MessageType.IMAGE, content = "", attachments = listOf(attachment("item-1", 0, AttachmentKind.IMAGE, TransferState.AVAILABLE)), viewOnce = true, viewedAt = 5L)
        val deleted = message("deleted", ALICE_DID, DAYS_AGO_3 + 1, type = MessageType.IMAGE, content = "", viewOnce = true)

        val rows = buildChatRows(listOf(withItem, deleted), OWN_DID)

        assertEquals(ViewOnceUi(ViewOnceStage.OPENED, null), rows.row("viewed").viewOnce)
        assertEquals(ViewOnceUi(ViewOnceStage.OPENED, null), rows.row("deleted").viewOnce)
    }

    @Test
    fun `should draw our own view-once photo as sent, never as opened`() {
        val rows = buildChatRows(
            listOf(message("mine", OWN_DID, DAYS_AGO_3, type = MessageType.IMAGE, content = "", attachments = listOf(attachment("item-1", 0, AttachmentKind.IMAGE, TransferState.UPLOADED)), viewOnce = true, viewedAt = 5L)),
            OWN_DID,
        )

        assertEquals(ViewOnceUi(ViewOnceStage.SENT, null), rows.row("mine").viewOnce)
        assertNull(rows.row("mine").media)
    }

    @Test
    fun `should quote a view-once photo by its kind and no text`() {
        val once = message("once", ALICE_DID, DAYS_AGO_3, type = MessageType.IMAGE, content = "", attachments = listOf(attachment("item-1", 0, AttachmentKind.IMAGE, TransferState.AVAILABLE)), viewOnce = true)
        val reply = message("reply", OWN_DID, DAYS_AGO_3 + 1, replyTo = ReplyTo(id = "once", senderId = ALICE_DID, kind = ReplyKind.IMAGE, text = null))

        val quote = buildChatRows(listOf(once, reply), OWN_DID).row("reply").quote

        assertEquals(ReplyKind.IMAGE, quote?.kind)
        assertNull(quote?.text)
    }

    private fun attachment(id: String, index: Int, kind: AttachmentKind, state: TransferState) = Attachment(
        id = id,
        index = index,
        kind = kind,
        mediaType = if (kind == AttachmentKind.IMAGE) "image/jpeg" else "application/pdf",
        sniffedType = null,
        filename = if (kind == AttachmentKind.FILE) "report.pdf" else null,
        size = 1_000,
        width = 1600,
        height = 1200,
        durationMs = null,
        transferState = state,
        transferredBytes = 0,
        peerFetchState = null,
    )

    @Test
    fun `previewOf gives the card of a message in a chat`() {
        val withPreview = message("m1", ALICE_DID, 1_000L).copy(
            linkPreview = LinkPreview("https://example.org/a", "Example", "A page", hasThumb = true),
        )

        val card = previewOf(withPreview, isWhistle = false)

        assertEquals("Example", card?.title)
        assertEquals("example.org", card?.host)
        assertTrue(card?.hasThumb == true)
        assertNull(previewOf(message("m2", ALICE_DID, 1_000L), isWhistle = false))
    }

    @Test
    fun `previewOf gives a whistle message with a link only the domain card`() {
        val stored = message("m1", ALICE_DID, 1_000L, content = "see https://www.nytimes.com/a/b?x=1 and https://other.org").copy(
            linkPreview = LinkPreview("https://example.org/a", "Example", "A page", hasThumb = true),
        )

        val card = previewOf(stored, isWhistle = true)

        assertTrue(card?.domainOnly == true)
        assertEquals("www.nytimes.com", card?.host)
        assertEquals("https://www.nytimes.com/a/b?x=1", card?.url)
        assertEquals("", card?.title)
        assertNull(card?.description)
        assertTrue(card?.hasThumb == false)
        assertFalse(previewOf(stored, isWhistle = false)?.domainOnly == true)
        assertEquals("Example", previewOf(stored, isWhistle = false)?.title)
        assertNull(previewOf(message("m2", ALICE_DID, 1_000L), isWhistle = true))
    }

    @Test
    fun `a bare domain in a whistle message gets a card that opens as https`() {
        val card = previewOf(message("m1", ALICE_DID, 1_000L, content = "try nytimes.com/x"), isWhistle = true)

        assertEquals("nytimes.com", card?.host)
        assertEquals("https://nytimes.com/x", card?.url)
    }

    @Test
    fun `the new messages line sits above the first unread message and breaks the run across it`() {
        val messages = listOf(
            message("read", ALICE_DID, timestamp = 1_000L),
            message("first", ALICE_DID, timestamp = 2_000L),
            message("second", ALICE_DID, timestamp = 3_000L),
        )

        val rows = buildChatRows(messages, OWN_DID, unreadAnchor = UnreadAnchor("first", 2))

        val order = rows.mapNotNull { (it as? ChatRow.MessageRow)?.id ?: (it as? ChatRow.NewMessagesRow)?.let { line -> "line:${line.count}" } }
        assertEquals(listOf("second", "first", "line:2", "read"), order)
        assertTrue(rows.row("first").startsRun)
        assertFalse(rows.row("read").joinsNext)
        assertTrue(rows.row("first").joinsNext)
    }

    @Test
    fun `there is no line without an anchor or when the anchor is not in the list`() {
        val messages = listOf(message("a", ALICE_DID, timestamp = 1_000L))

        assertTrue(buildChatRows(messages, OWN_DID).none { it is ChatRow.NewMessagesRow })
        assertTrue(buildChatRows(messages, OWN_DID, unreadAnchor = UnreadAnchor("gone", 3)).none { it is ChatRow.NewMessagesRow })
    }

    private fun List<ChatRow>.messageIds(): List<String> = filterIsInstance<ChatRow.MessageRow>().map { it.id }

    private fun List<ChatRow>.row(id: String): ChatRow.MessageRow = filterIsInstance<ChatRow.MessageRow>().first { it.id == id }

    private fun message(
        id: String,
        senderId: String,
        timestamp: Long,
        type: MessageType = MessageType.TEXT,
        status: MessageStatus = MessageStatus.SENT,
        attachments: List<Attachment> = emptyList(),
        content: String = "Message body",
        replyTo: ReplyTo? = null,
        wireId: String = id,
        wireSenderId: String = senderId,
        ttlSecs: Int? = null,
        expiresAt: Long? = null,
        viewOnce: Boolean = false,
        viewedAt: Long? = null,
    ): Message = Message(
        id = id,
        wireId = wireId,
        wireSenderId = wireSenderId,
        conversationId = "conversation_1",
        senderId = senderId,
        content = content,
        timestamp = timestamp,
        status = status,
        type = type,
        attachments = attachments,
        replyTo = replyTo,
        ttlSecs = ttlSecs,
        expiresAt = expiresAt,
        viewOnce = viewOnce,
        viewedAt = viewedAt,
    )

    private companion object {
        const val OWN_DID = "did:peer:2.Ez6LSpSelf"
        const val ALICE_DID = "did:peer:2.Ez6LSpAlice"
        const val BOB_DID = "did:peer:2.Ez6LSpBob"

        /** Old enough that its date separator can never collide with today's or yesterday's. */
        val DAYS_AGO_3: Long = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000
    }
}
