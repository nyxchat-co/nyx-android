package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.AttachmentEntity
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.MessageReactionEntity
import com.nyx.nyxchat.data.local.database.entity.MessageRecipientEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.ReplyKind
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.model.ReplyToCodec
import com.nyx.nyxchat.domain.repository.ControlOutcome
import com.nyx.nyxchat.domain.repository.ExpiryResult
import com.nyx.nyxchat.domain.repository.ViewOnceOpen
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The lifetimes of messages over a real in-memory database ([MessageLifetimeRepositoryImpl]): the
 * clocks the status writes start, the sweep that ends them (also in a process that has just
 * started), what it removes and what it leaves, and the one look of a view-once message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageLifetimeRepositoryImplTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val GROUP = "group-1"
        const val WHISTLE = "whistle-1"
        const val PEER = "did:key:zPeer"
        const val OUR = "did:key:zOur"
        const val NOW = 1_800_000_000_000L
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
    }

    private lateinit var database: TestAppDatabase
    private var now = NOW
    private val clock = StorageClock { now }
    private val inFlight = SendsInFlight()
    private val removedFiles = mutableListOf<String>()
    private var decryptedCleared = 0
    private val removedPacked = mutableListOf<String>()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(conversation(DIRECT, ConversationType.DIRECT, unread = 3))
        database.conversationDao().insertConversation(conversation(GROUP, ConversationType.GROUP))
        database.conversationDao().insertConversation(conversation(WHISTLE, ConversationType.WHISTLE))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun conversation(id: String, type: ConversationType, unread: Int = 0) = ConversationEntity(
        id = id,
        displayName = null,
        participants = "[]",
        timestamp = 0,
        type = type.name,
        status = ConversationStatus.ACTIVE.name,
        unreadCount = unread,
    )

    /** A fresh instance over the same database: a new process, with no memory of the last one. */
    private fun repository() = MessageLifetimeRepositoryImpl(
        database.messageDao(),
        database.attachmentDao(),
        InlineTransactionRunner,
        MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { now },
        clock,
        deleteFiles = { removedFiles += it },
        clearDecrypted = { decryptedCleared++ },
        removePacked = { removedPacked += it },
        inFlight = inFlight,
    )

    private val repo by lazy { repository() }

    private suspend fun store(
        id: String,
        conversation: String = DIRECT,
        received: Boolean = true,
        status: MessageStatus = MessageStatus.DELIVERED,
        ttlSecs: Int? = null,
        expiresAt: Long? = null,
        viewOnce: Boolean = false,
        viewedAt: Long? = null,
        type: MessageType = MessageType.TEXT,
        replyQuote: String? = null,
        replyTo: String? = null,
        timestamp: Long = NOW,
        content: String = "hello",
    ): MessageEntity {
        val row = MessageEntity(
            id = id,
            wireId = if (received) "wire-$id" else id,
            conversationId = conversation,
            senderId = if (received) PEER else OUR,
            content = content,
            timestamp = timestamp,
            status = status.name,
            type = type.name,
            ttlSecs = ttlSecs,
            expiresAt = expiresAt,
            viewOnce = viewOnce,
            viewedAt = viewedAt,
            replyQuote = replyQuote,
            replyToMessageId = replyTo,
        )
        database.messageDao().insertNewMessage(row)
        return row
    }

    private suspend fun item(messageId: String, state: TransferState, file: String? = "file-$messageId.nyx", index: Int = 0) {
        val message = checkNotNull(database.messageDao().getMessageById(messageId)) { "message $messageId is stored first" }
        database.attachmentDao().insertAttachments(
            listOf(
                AttachmentEntity(
                    id = "att-$messageId-$index",
                    messageId = messageId,
                    conversationId = message.conversationId,
                    messageTimestamp = message.timestamp,
                    itemIndex = index,
                    kind = "IMAGE",
                    mediaType = "image/jpeg",
                    size = 10,
                    paddedSize = 16,
                    localFile = file,
                    transferState = state.name,
                ),
            ),
        )
    }

    private suspend fun row(id: String) = database.messageDao().getMessageById(id)

    private suspend fun ids(conversation: String = DIRECT) = database.messageDao().getMessagesForConversation(conversation).first().map { it.id }.toSet()

    // clocks

    @Test
    fun `should start the clock of our own message when the mediator takes it`() = runTest {
        store("m1", received = false, status = MessageStatus.SENDING, ttlSecs = 3_600)
        val before = System.currentTimeMillis()

        database.messageDao().transitionStatus("m1", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)

        val expiresAt = row("m1")!!.expiresAt!!
        assertTrue(expiresAt in (before - 1_000 + HOUR)..(System.currentTimeMillis() + 1_000 + HOUR))
    }

    @Test
    fun `should start the clock a copy of our own message was filed without, from its send, and of no other row`() = runTest {
        database.conversationDao().insertConversation(conversation("note", ConversationType.NOTE_TO_SELF))
        val sent = 1_000_000L
        suspend fun ofOurs(id: String, status: MessageStatus, conversation: String = DIRECT, timestamp: Long = sent) =
            store(id, conversation, received = false, status = status, ttlSecs = 3_600, timestamp = timestamp)
        // An attachment filed by an earlier version does not say it came from another device: it is SENT all the same
        ofOurs("copy", MessageStatus.SENT)
        store("receipted", status = MessageStatus.READ, ttlSecs = 3_600, timestamp = sent)
        database.messageDao().markFromSync(PEER, "wire-receipted")
        ofOurs("ahead", MessageStatus.SENT, timestamp = Long.MAX_VALUE / 2)
        ofOurs("sending", MessageStatus.SENDING)
        ofOurs("failed", MessageStatus.FAILED)
        ofOurs("scheduled", MessageStatus.SCHEDULED)
        ofOurs("note", MessageStatus.SENT, conversation = "note")
        store("unread", ttlSecs = 3_600, timestamp = sent)
        val before = System.currentTimeMillis()

        repo.startMissingClocks()

        assertEquals(listOf(sent + HOUR, sent + HOUR), listOf("copy", "receipted").map { row(it)!!.expiresAt })
        assertTrue(row("ahead")!!.expiresAt!! in (before - 1_000 + HOUR)..(System.currentTimeMillis() + 1_000 + HOUR))
        for (id in listOf("sending", "failed", "scheduled", "unread")) assertNull(id, row(id)!!.expiresAt)
        assertNull(database.messageDao().getMessageById("note")!!.expiresAt)
    }

    @Test
    fun `should not start a clock for a message with no lifetime or one that failed`() = runTest {
        store("m1", received = false, status = MessageStatus.SENDING)
        store("m2", received = false, status = MessageStatus.SENDING, ttlSecs = 3_600)

        database.messageDao().transitionStatus("m1", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        database.messageDao().transitionStatus("m2", listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)

        assertNull(row("m1")!!.expiresAt)
        assertNull(row("m2")!!.expiresAt)
    }

    @Test
    fun `should start the clock once and let a later status keep it`() = runTest {
        store("m1", received = false, status = MessageStatus.SENDING, ttlSecs = 300)
        database.messageDao().transitionStatus("m1", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)
        val started = row("m1")!!.expiresAt

        database.messageDao().updateMessageStatus("m1", MessageStatus.DELIVERED.name)

        assertEquals(started, row("m1")!!.expiresAt)
    }

    @Test
    fun `should start the clock of a delivered receipt that beat the send to its settle`() = runTest {
        store("m1", received = false, status = MessageStatus.SENDING, ttlSecs = 300)

        database.messageDao().updateMessageStatus("m1", MessageStatus.DELIVERED.name)

        assertNotNull(row("m1")!!.expiresAt)
    }

    @Test
    fun `should start the clock of a received message when its chat is read, not before`() = runTest {
        store("m1", ttlSecs = 300)
        store("m2")
        assertNull(row("m1")!!.expiresAt)

        database.messageDao().markIncomingAsRead(DIRECT, OUR)

        assertNotNull(row("m1")!!.expiresAt)
        assertNull("a message with no lifetime has no clock", row("m2")!!.expiresAt)
    }

    @Test
    fun `should start the clock of a received message read one by one`() = runTest {
        store("m1", ttlSecs = 300)

        database.messageDao().updateMessageStatus("m1", MessageStatus.READ.name)

        assertNotNull(row("m1")!!.expiresAt)
    }

    // expiry

    @Test
    fun `should remove a message at its time and keep one that is not due`() = runTest {
        store("due", expiresAt = NOW - 1)
        store("later", expiresAt = NOW + HOUR)
        store("none")

        val result = repo.expireDue()

        assertEquals(ExpiryResult(expired = 1, heldBack = 0), result)
        assertEquals(setOf("later", "none"), ids())
    }

    @Test
    fun `should remove a message exactly when its time arrives`() = runTest {
        store("m1", expiresAt = NOW + HOUR)

        assertEquals(0, repo.expireDue().expired)
        now += HOUR
        assertEquals(1, repo.expireDue().expired)
    }

    @Test
    fun `should finish a deadline that passed while the process was dead`() = runTest {
        store("m1", expiresAt = NOW + HOUR)
        store("m2", expiresAt = NOW + 2 * HOUR)
        repo.expireDue()
        // The process dies here; the phone is off for a day
        now += DAY

        val afterRestart = repository().expireDue()

        assertEquals(2, afterRestart.expired)
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `should delete the items, their files and the decrypted copies`() = runTest {
        store("m1", expiresAt = NOW - 1, type = MessageType.IMAGE, content = "")
        item("m1", TransferState.AVAILABLE)
        item("m1", TransferState.AVAILABLE, file = "second.nyx", index = 1)

        repo.expireDue()

        assertEquals(setOf("file-m1.nyx", "second.nyx"), removedFiles.toSet())
        assertEquals(1, decryptedCleared)
        assertTrue(database.attachmentDao().getAttachmentsForMessage("m1").isEmpty())
    }

    @Test
    fun `should not empty the decrypted copies for a text message`() = runTest {
        store("m1", expiresAt = NOW - 1)

        repo.expireDue()

        assertEquals(0, decryptedCleared)
    }

    @Test
    fun `should remove the packed copy and the reactions of an expired message`() = runTest {
        store("m1", expiresAt = NOW - 1)
        database.messageDao().upsertReaction(MessageReactionEntity("m1", PEER, "👍", 5))

        repo.expireDue()

        assertEquals(listOf("m1"), removedPacked)
        assertTrue(database.messageDao().getReactions("m1").isEmpty())
    }

    @Test
    fun `should leave a tombstone for a received message so a resend is not stored`() = runTest {
        store("m1", expiresAt = NOW - 1)

        repo.expireDue()

        assertTrue(database.messageDao().isTombstoned(PEER, "wire-m1", NOW))
        assertTrue("it holds for 35 days", database.messageDao().isTombstoned(PEER, "wire-m1", NOW + 34 * DAY))
        assertFalse(database.messageDao().isTombstoned(PEER, "wire-m1", NOW + 36 * DAY))
    }

    @Test
    fun `should not leave a tombstone for a message of our own`() = runTest {
        store("m1", received = false, status = MessageStatus.SENT, expiresAt = NOW - 1)

        repo.expireDue()

        assertFalse(database.messageDao().isTombstoned(OUR, "m1", NOW))
    }

    @Test
    fun `should drop a reaction that arrives after the message expired`() = runTest {
        store("m1", expiresAt = NOW - 1)
        repo.expireDue()
        val control = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { now }
        val frame = com.nyx.nyxchat.domain.control.ReactionFrame("wire-m1", PEER, "👍", 9)

        val outcome = control.applyReaction(DIRECT, PEER, frame, "{}")

        assertEquals(ControlOutcome.IGNORED, outcome)
    }

    @Test
    fun `should blank the snippet of a reply to an expired message`() = runTest {
        store("orig", expiresAt = NOW - 1, content = "the secret")
        val quote = ReplyToCodec.encode(ReplyTo("wire-orig", PEER, ReplyKind.TEXT, "the secret"))
        store("reply", replyQuote = quote, replyTo = "wire-orig", timestamp = NOW + 1)

        repo.expireDue()

        val reply = row("reply")!!
        assertNull(ReplyToCodec.decode(reply.replyQuote)!!.text)
    }

    @Test
    fun `should remove the control-outbox rows that name an expired message`() = runTest {
        store("m1", expiresAt = NOW - 1)
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.REACTION.name, DIRECT, PEER, "wire-m1", PEER, NOW))

        repo.expireDue()

        assertTrue(database.messageControlOutboxDao().getAll().isEmpty())
    }

    @Test
    fun `should keep the delete owed to the peers when a message of ours expires`() = runTest {
        store("m1", received = false, expiresAt = NOW - 1)
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DELETE.name, DIRECT, OUR, "m1", PEER, NOW - 10))
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.REACTION.name, DIRECT, OUR, "m1", PEER, NOW - 10))

        repo.expireDue()

        assertNull(row("m1"))
        assertEquals(listOf(ControlOutboxKind.DELETE.name), database.messageControlOutboxDao().getAll().map { it.kind })
    }

    @Test
    fun `should lower the unread count to the messages that are left unread`() = runTest {
        // Three unread incoming messages, one of them expires without having been read
        store("u1", status = MessageStatus.DELIVERED, expiresAt = NOW - 1)
        store("u2", status = MessageStatus.DELIVERED)
        store("u3", status = MessageStatus.DELIVERED)

        repo.expireDue()

        assertEquals(2, database.conversationDao().getConversationById(DIRECT)!!.unreadCount)
    }

    @Test
    fun `should leave a message with an item in transfer until the transfer ends`() = runTest {
        store("m1", expiresAt = NOW - 1, type = MessageType.IMAGE, content = "")
        item("m1", TransferState.DOWNLOADING)

        val held = repo.expireDue()

        assertEquals(ExpiryResult(expired = 0, heldBack = 1), held)
        assertEquals(setOf("m1"), ids())

        database.attachmentDao().transitionItem("att-m1-0", listOf(TransferState.DOWNLOADING.name), TransferState.AVAILABLE.name)
        assertEquals(ExpiryResult(expired = 1, heldBack = 0), repo.expireDue())
    }

    @Test
    fun `should not touch a whistle thread whatever its rows say`() = runTest {
        store("w1", conversation = WHISTLE, expiresAt = NOW - 1)

        val result = repo.expireDue()

        assertEquals(0, result.expired)
        assertEquals(setOf("w1"), ids(WHISTLE))
        assertNull("no clock runs for a whistle", database.messageDao().observeNextExpiry().first())
    }

    @Test
    fun `should report the earliest deadline of direct and group chats`() = runTest {
        store("a", expiresAt = NOW + 2 * HOUR)
        store("b", conversation = GROUP, expiresAt = NOW + HOUR)
        store("w", conversation = WHISTLE, expiresAt = NOW + 1)

        assertEquals(NOW + HOUR, repo.observeNextExpiry().first())
    }

    @Test
    fun `should remove more than one batch`() = runTest {
        repeat(MessageLifetimeRepositoryImpl.BATCH + 7) { store("m$it", expiresAt = NOW - 1, timestamp = NOW + it) }

        val result = repo.expireDue()

        assertEquals(MessageLifetimeRepositoryImpl.BATCH + 7, result.expired)
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `should leave a message that expired out of the chat list preview`() = runTest {
        store("old", timestamp = NOW - 10)
        store("gone", expiresAt = 1, timestamp = NOW)

        assertEquals("old", database.messageDao().getLatestMessageForConversation(DIRECT)!!.id)
    }

    // a message left waiting for the other side

    // A waiting row of 60 s lifetime that was sent at 0 ran out at 60 s and is given up 30 days after its send
    private suspend fun waiting(id: String, status: MessageStatus = MessageStatus.SENDING, group: Boolean = false) {
        store(id, received = false, status = status, ttlSecs = 60, expiresAt = 60_000)
        if (group) database.messageDao().insertRecipients(listOf(MessageRecipientEntity(id, "did:key:zMember", "AWAITING_SESSION", NOW)))
    }

    private val giveUp = 30 * DAY

    @Test
    fun `should start the clock at the send when a message is left waiting`() = runTest {
        store("m1", received = false, status = MessageStatus.SENDING, ttlSecs = 3_600)
        store("m2", received = false, status = MessageStatus.SENDING)
        store("m3", received = false, status = MessageStatus.SENDING, ttlSecs = 3_600, expiresAt = NOW + 5)
        val before = System.currentTimeMillis()

        database.messageDao().startClockWhileWaiting("m1")
        database.messageDao().startClockWhileWaiting("m2")
        database.messageDao().startClockWhileWaiting("m3")

        assertTrue(row("m1")!!.expiresAt!! in (before - 1_000 + HOUR)..(System.currentTimeMillis() + 1_000 + HOUR))
        assertEquals(MessageStatus.SENDING.name, row("m1")!!.status)
        assertNull("no lifetime, no clock", row("m2")!!.expiresAt)
        assertEquals("a clock that runs keeps its time", NOW + 5, row("m3")!!.expiresAt)
    }

    @Test
    fun `should hide a waiting message past its time and leave it unswept`() = runTest {
        store("old", received = false, timestamp = NOW - 10)
        waiting("wait")
        now = 5 * DAY

        val result = repo.expireDue()

        assertEquals("old", database.messageDao().getLatestMessageForConversation(DIRECT)!!.id)
        assertEquals(0, result.expired)
        assertEquals(setOf("old", "wait"), ids())
        assertEquals("the sweep does not wake for it before its give-up time", giveUp, repo.observeNextExpiry().first())
    }

    @Test
    fun `should delete a hidden message on the next pass once it has gone out`() = runTest {
        waiting("wait")
        now = 5 * DAY
        repo.expireDue()

        database.messageDao().transitionStatus("wait", listOf(MessageStatus.SENDING.name), MessageStatus.SENT.name)

        assertNull("it does not reappear in between", database.messageDao().getLatestMessageForConversation(DIRECT))
        assertEquals(1, repo.expireDue().expired)
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `should delete a hidden message that never goes out 30 days after its send`() = runTest {
        waiting("wait")
        now = giveUp - 1
        assertEquals(0, repo.expireDue().expired)

        now = giveUp

        assertEquals(1, repo.expireDue().expired)
        assertTrue(ids().isEmpty())
    }

    @Test
    fun `should sweep a row that is not waiting at its own time`() = runTest {
        store("sent", received = false, status = MessageStatus.SENT, ttlSecs = 60, expiresAt = 60_000)
        now = 5 * DAY

        assertEquals(1, repo.expireDue().expired)
    }

    @Test
    fun `should keep a failed message and a group message with a copy awaiting a session past their time`() = runTest {
        waiting("failed", MessageStatus.FAILED)
        waiting("group", MessageStatus.SENT, group = true)
        now = 5 * DAY

        assertEquals(0, repo.expireDue().expired)

        now = giveUp
        assertEquals(2, repo.expireDue().expired)
    }

    @Test
    fun `should leave a row a send attempt holds when it is given up`() = runTest {
        waiting("wait")
        now = giveUp
        inFlight.enter("wait")

        val held = repo.expireDue()

        assertEquals(0, held.expired)
        assertEquals(1, held.heldBack)
        assertEquals(setOf("wait"), ids())
        inFlight.leave("wait")
        assertEquals(1, repo.expireDue().expired)
    }

    @Test
    fun `should leave a pinned message past its time out of the pins`() = runTest {
        store("pinned", received = false, status = MessageStatus.SENDING, ttlSecs = 60, expiresAt = 1)
        database.messageDao().applyPin("pinned", 1, 0L, OUR)

        assertTrue(database.messageDao().getActivePins(DIRECT, 10).isEmpty())
        assertTrue(database.messageDao().observePinned(DIRECT).first().isEmpty())
    }

    // view once

    @Test
    fun `should let a received view-once message be opened once`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)

        assertEquals(ViewOnceOpen.OPENED, repo.openViewOnce("v1"))
        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("v1"))

        assertEquals(NOW, row("v1")!!.viewedAt)
    }

    @Test
    fun `should refuse the second open even from another process`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        assertEquals(ViewOnceOpen.REFUSED, repository().openViewOnce("v1"))
    }

    @Test
    fun `should not open our own view-once message, a plain message or a missing one`() = runTest {
        store("own", received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "")
        store("plain")

        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("own"))
        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("plain"))
        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("missing"))
        assertNull(row("own")!!.viewedAt)
    }

    @Test
    fun `should delete the item and its file once consumed and keep the row as opened`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        repo.consumeViewOnce("v1")

        assertTrue(database.attachmentDao().getAttachmentsForMessage("v1").isEmpty())
        assertEquals(listOf("file-v1.nyx"), removedFiles)
        assertEquals(1, decryptedCleared)
        val kept = row("v1")!!
        assertEquals(NOW, kept.viewedAt)
        assertTrue(kept.viewOnce)
        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("v1"))
    }

    @Test
    fun `should keep no queued copy of a view once that was used up, for any other device`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:theirs"))
        store("v1", received = false, viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        val inner = JSONObject().put("id", "v1").put("type", "https://didcomm.org/basicmessage/2.0/message").put("body", "{}").toString()
        database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = SyncWire.encode(SyncItem.Sent(DIRECT, inner)).toString(), queuedAt = NOW))

        repo.consumeViewOnce("v1")

        assertTrue(database.deviceDao().syncItemsOf("d1").isEmpty())
    }

    @Test
    fun `a received message that expires or is used up takes the copy that waits for a linked device`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:theirs"))
        store("due", expiresAt = NOW - 1)
        store("once", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("once", TransferState.AVAILABLE)
        store("stays")
        for (wireId in listOf("wire-due", "wire-once", "wire-stays")) {
            val inner = JSONObject().put("id", wireId).put("type", "https://didcomm.org/basicmessage/2.0/message").put("body", "{}").toString()
            database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = SyncWire.encode(SyncItem.Recv(DIRECT, PEER, NOW, inner)).toString(), queuedAt = NOW))
        }

        repo.expireDue()
        repo.openViewOnce("once")
        repo.consumeViewOnce("once")

        assertEquals(listOf("wire-stays"), database.deviceDao().syncItemsOf("d1").map { JSONObject(it.item).getJSONObject("inner").getString("id") })
    }

    @Test
    fun `should consume twice as once`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        repo.consumeViewOnce("v1")
        repo.consumeViewOnce("v1")

        assertEquals(listOf("file-v1.nyx"), removedFiles)
    }

    @Test
    fun `should finish a look that was opened and never closed after a kill`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        // The process dies with the viewer open; the next one has no viewer
        val swept = repository().consumeViewOnceBacklog()

        assertEquals(1, swept)
        assertTrue(database.attachmentDao().getAttachmentsForMessage("v1").isEmpty())
        assertEquals(listOf("file-v1.nyx"), removedFiles)
    }

    @Test
    fun `should leave the look alone while this process still has the viewer on it`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        assertEquals(0, repo.consumeViewOnceBacklog())

        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("v1").size)
    }

    @Test
    fun `should leave a look alone that the backlog sweep sees between the commit and the return of the open`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        val real = database.messageDao()
        var swept = -1
        lateinit var sweeping: MessageLifetimeRepositoryImpl
        val hooked = object : MessageDao by real {
            override suspend fun markViewed(messageId: String, viewedAt: Long): Int {
                val changed = real.markViewed(messageId, viewedAt)
                // The watcher of the backlog runs on its own thread once the write is committed
                swept = sweeping.consumeViewOnceBacklog()
                return changed
            }
        }
        sweeping = MessageLifetimeRepositoryImpl(
            hooked,
            database.attachmentDao(),
            InlineTransactionRunner,
            MessageControlRepositoryImpl(real, database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { now },
            clock,
            deleteFiles = { removedFiles += it },
            clearDecrypted = { decryptedCleared++ },
            removePacked = { removedPacked += it },
        )

        assertEquals(ViewOnceOpen.OPENED, sweeping.openViewOnce("v1"))

        assertEquals(0, swept)
        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("v1").size)
        assertTrue(removedFiles.isEmpty())
    }

    @Test
    fun `should keep the mark of a look that is still open when a second tap is refused`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)
        repo.openViewOnce("v1")

        assertEquals(ViewOnceOpen.REFUSED, repo.openViewOnce("v1"))

        // The second tap does not take the mark of the first look away
        assertEquals(0, repo.consumeViewOnceBacklog())
        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("v1").size)
    }

    @Test
    fun `should not touch a view-once message nobody opened`() = runTest {
        store("v1", viewOnce = true, type = MessageType.IMAGE, content = "")
        item("v1", TransferState.AVAILABLE)

        assertEquals(0, repo.consumeViewOnceBacklog())

        assertEquals(1, database.attachmentDao().getAttachmentsForMessage("v1").size)
    }

    @Test
    fun `should delete our own view-once item once the mediator took it and nothing is owed`() = runTest {
        store("s1", received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "")
        item("s1", TransferState.UPLOADED)

        assertEquals(1, repo.consumeViewOnceBacklog())

        assertTrue(database.attachmentDao().getAttachmentsForMessage("s1").isEmpty())
        assertNotNull("the row stays", row("s1"))
    }

    @Test
    fun `should keep our own view-once item while it is not sent`() = runTest {
        store("s1", received = false, status = MessageStatus.SENDING, viewOnce = true, type = MessageType.IMAGE, content = "")
        item("s1", TransferState.UPLOADED)
        store("s2", received = false, status = MessageStatus.FAILED, viewOnce = true, type = MessageType.IMAGE, content = "", timestamp = NOW + 1)
        item("s2", TransferState.UPLOADED)

        assertEquals(0, repo.consumeViewOnceBacklog())
    }

    @Test
    fun `should keep our own group view-once item while a recipient copy is owed`() = runTest {
        for ((id, status) in listOf("g1" to "SENDING", "g2" to "FAILED", "g3" to "AWAITING_SESSION")) {
            store(id, conversation = GROUP, received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "", timestamp = NOW + id.last().code)
            item(id, TransferState.UPLOADED)
            database.messageDao().insertRecipients(listOf(MessageRecipientEntity(id, "did:key:zMember", status, NOW)))
        }

        assertEquals(0, repo.consumeViewOnceBacklog())
        assertEquals(3, listOf("g1", "g2", "g3").count { database.attachmentDao().getAttachmentsForMessage(it).isNotEmpty() })
    }

    @Test
    fun `should count the view-once items that have no use left`() = runTest {
        store("s1", received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "")
        item("s1", TransferState.UPLOADED)
        store("v1", viewOnce = true, viewedAt = NOW, type = MessageType.IMAGE, content = "", timestamp = NOW + 1)
        item("v1", TransferState.AVAILABLE)
        store("v2", viewOnce = true, type = MessageType.IMAGE, content = "", timestamp = NOW + 2)
        item("v2", TransferState.AVAILABLE)

        assertEquals(2, repo.observeViewOnceBacklog().first())
    }

    @Test
    fun `should stamp a lifetime on a row only while its clock has not started`() = runTest {
        store("fresh", received = false, status = MessageStatus.FAILED, ttlSecs = 300)
        store("running", received = false, status = MessageStatus.SENT, ttlSecs = 300, expiresAt = NOW + 300_000)

        database.messageDao().stampLifetime("fresh", null)
        database.messageDao().stampLifetime("running", null)

        assertNull(row("fresh")!!.ttlSecs)
        assertEquals(300, row("running")!!.ttlSecs)
    }

    @Test
    fun `should leave the lifetime of a row that went out as it is, none included`() = runTest {
        store("delivered", received = false, status = MessageStatus.DELIVERED)
        store("read", received = false, status = MessageStatus.READ)
        store("sent", received = false, status = MessageStatus.SENT)

        assertEquals(0, database.messageDao().stampLifetime("delivered", 3_600))
        assertEquals(0, database.messageDao().stampLifetime("read", 3_600))
        assertEquals(0, database.messageDao().stampLifetime("sent", 3_600))

        assertNull(row("delivered")!!.ttlSecs)
        assertNull(row("read")!!.ttlSecs)
        assertNull(row("sent")!!.ttlSecs)
    }

    @Test
    fun `should leave a consumed view-once message out of the resend of our own messages`() = runTest {
        store("s1", received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "")
        item("s1", TransferState.UPLOADED)
        store("s2", received = false, status = MessageStatus.SENT, viewOnce = true, type = MessageType.IMAGE, content = "", timestamp = NOW + 1)
        item("s2", TransferState.UPLOADED)
        store("t1", received = false, status = MessageStatus.SENT, timestamp = NOW + 2)
        repo.consumeViewOnce("s1")

        val resend = database.messageDao().getOwnMessagesSince(DIRECT, PEER, listOf(MessageStatus.SENT.name), 0, emptyList(), 0, 10)

        assertEquals(listOf("s2", "t1"), resend.map { it.id })
    }
}
