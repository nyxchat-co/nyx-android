package com.nyx.nyxchat.domain.control.handler

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.repository.MessageControlRepositoryImpl
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.ContactConfirmCodec
import com.nyx.nyxchat.domain.control.ContactMerge
import com.nyx.nyxchat.domain.control.ContactMergeCodec
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.RemoteDeleteResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * The five control-frame handlers over a real in-memory database, each given a frame the way the
 * ratchet pipeline hands it over: a JSON document with the proven `from`. A frame is applied once and
 * twice alike, a sender no direct or group conversation takes it from changes nothing, an unreadable
 * body is dropped, and a database failure propagates so the inbound journal runs the frame again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlFrameHandlersTest {

    private companion object {
        const val DIRECT = "direct-1"
        const val PEER = "did:key:zPeer"
        const val OUR = "did:key:zOur"
        const val MSG = "msg-1"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private val sender: ControlFrameSender = mock()
    private val notifier: IncomingNotifier = mock()
    private val clearer: IncomingNotificationsClearer = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(ConversationEntity(id = DIRECT, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        database.messageDao().insertNewMessage(MessageEntity(id = "local-$MSG", wireId = MSG, conversationId = DIRECT, senderId = PEER, content = "original", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name))
        whenever(sender.resolve(PEER)).thenReturn(ControlFrameSender.Resolved(conversation(), OUR))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun conversation(type: ConversationType = ConversationType.DIRECT) = Conversation(
        id = DIRECT,
        name = "Chat",
        participants = listOf(Participant(OUR, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true), Participant(PEER, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false)),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    private val repository get() = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { NOW }

    private fun reactionHandler(resolver: ControlFrameSender = sender) = IncomingReactionHandler(resolver, repository, notifier, clearer)

    private fun frame(type: String, body: JSONObject, from: String = PEER) = JSONObject().put("id", "frame-1").put("type", type).put("from", from).put("body", body).toString()

    private suspend fun disappear() = database.conversationDao().getConversationById(DIRECT)?.let { it.disappearSecs to it.disappearRev }

    // chat-timer

    @Test
    fun `chat-timer should set the timer once and twice alike`() = runTest {
        val handler = IncomingChatTimerHandler(sender, repository)
        val message = frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 3_600).put("rev", 2))

        handler.handleMessage(message)
        handler.handleMessage(message)

        assertEquals(3_600 to 2L, disappear())
        assertEquals(1, database.messageDao().getMessagesForConversation(DIRECT).first().count { it.type == MessageType.SYSTEM.name })
    }

    @Test
    fun `chat-timer should draw its system line at the time the mediator delivered the frame`() = runTest {
        val deliveredAt = 1_700_000_000_000L
        val message = JSONObject(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 3_600).put("rev", 2))).put("received_at", deliveredAt).toString()

        IncomingChatTimerHandler(sender, repository).handleMessage(message)

        val line = database.messageDao().getMessagesForConversation(DIRECT).first().single { it.type == MessageType.SYSTEM.name }
        assertEquals(deliveredAt, line.timestamp)
    }

    @Test
    fun `chat-timer should draw its system line at the local clock when the frame carries no delivery time`() = runTest {
        val before = System.currentTimeMillis()

        IncomingChatTimerHandler(sender, repository).handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 3_600).put("rev", 2)))

        val line = database.messageDao().getMessagesForConversation(DIRECT).first().single { it.type == MessageType.SYSTEM.name }
        assertTrue(line.timestamp >= before)
    }

    @Test
    fun `chat-timer should change nothing for a sender no conversation takes it from`() = runTest {
        whenever(sender.resolve(PEER)).thenReturn(null)

        IncomingChatTimerHandler(sender, repository).handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 3_600).put("rev", 2)))

        assertEquals(0 to 0L, disappear())
    }

    @Test
    fun `chat-timer should drop an unreadable body and a frame of another type`() = runTest {
        val handler = IncomingChatTimerHandler(sender, repository)

        handler.handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 10).put("rev", 2)))
        handler.handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", "3600").put("rev", 2)))
        handler.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("secs", 3_600).put("rev", 2)))
        handler.handleMessage("not json")

        assertEquals(0 to 0L, disappear())
        verify(sender, never()).resolve(any())
    }

    @Test
    fun `chat-timer should let a database failure out so the journal retries`() = runTest {
        whenever(sender.resolve(PEER)).thenThrow(IllegalStateException("database"))

        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                IncomingChatTimerHandler(sender, repository).handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 3_600).put("rev", 2)))
            }
        }
    }

    // reaction

    @Test
    fun `reaction should set the reaction once and twice alike without any other change`() = runTest {
        val handler = reactionHandler()
        val message = frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "👍").put("at", 4))

        handler.handleMessage(message)
        handler.handleMessage(message)

        assertEquals(listOf("👍"), database.messageDao().getReactions("local-$MSG").map { it.emoji })
        val conversation = checkNotNull(database.conversationDao().getConversationById(DIRECT))
        assertEquals(0, conversation.unreadCount)
        assertEquals(0L, conversation.timestamp)
    }

    @Test
    fun `reaction our other device sent is applied as ours and notifies nobody`() = runTest {
        database.messageDao().insertNewMessage(MessageEntity(id = "ours-1", wireId = "ours-1", conversationId = DIRECT, senderId = OUR, wireSenderId = OUR, content = "mine", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        whenever(sender.resolveOwn(OUR, DIRECT)).thenReturn(ControlFrameSender.Resolved(conversation(), OUR))
        val own = JSONObject(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("emoji", "👍").put("at", 5), from = OUR)).put("sync_conv", DIRECT).toString()

        reactionHandler().handleMessage(own)

        assertEquals(listOf("👍"), database.messageDao().getReactions("ours-1").map { it.emoji })
        verify(notifier, never()).notifyIncoming(any())
    }

    @Test
    fun `reaction should notify only for someone else's reaction to a message of ours`() = runTest {
        database.messageDao().insertNewMessage(MessageEntity(id = "ours-1", wireId = "ours-1", conversationId = DIRECT, senderId = OUR, wireSenderId = OUR, content = "mine", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        val handler = reactionHandler()

        handler.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "👍").put("at", 4)))
        verify(notifier, never()).notifyIncoming(any())

        handler.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("emoji", "👍").put("at", 5)))
        verify(notifier).notifyIncoming(NotificationKind.REACTION)
    }

    @Test
    fun `reaction marked late is applied and notifies nobody`() = runTest {
        database.messageDao().insertNewMessage(MessageEntity(id = "ours-1", wireId = "ours-1", conversationId = DIRECT, senderId = OUR, wireSenderId = OUR, content = "mine", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        val late = InboundSync.markLate(JSONObject(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("emoji", "👍").put("at", 5)))).toString()

        reactionHandler().handleMessage(late)

        assertEquals(listOf("👍"), database.messageDao().getReactions("ours-1").map { it.emoji })
        verify(notifier, never()).notifyIncoming(any())
    }

    @Test
    fun `reaction should not notify in a muted chat`() = runTest {
        database.messageDao().insertNewMessage(MessageEntity(id = "ours-1", wireId = "ours-1", conversationId = DIRECT, senderId = OUR, wireSenderId = OUR, content = "mine", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        whenever(sender.resolve(PEER)).thenReturn(ControlFrameSender.Resolved(conversation().copy(mutedUntil = Long.MAX_VALUE), OUR))

        reactionHandler().handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("emoji", "👍").put("at", 5)))

        verify(notifier, never()).notifyIncoming(any())
    }

    @Test
    fun `reaction removal should take the notification back once no other reaction is left`() = runTest {
        database.messageDao().insertNewMessage(MessageEntity(id = "ours-1", wireId = "ours-1", conversationId = DIRECT, senderId = OUR, wireSenderId = OUR, content = "mine", timestamp = NOW, status = MessageStatus.SENT.name, type = MessageType.TEXT.name))
        whenever(clearer.showingSince(NotificationKind.REACTION)).thenReturn(0L)
        val handler = reactionHandler()

        handler.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("emoji", "👍").put("at", 5)))
        handler.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "ours-1").put("from", OUR).put("at", 6)))

        verify(clearer).clearIncoming(setOf(NotificationKind.REACTION))
    }

    @Test
    fun `reaction should change nothing for an unresolved sender or a bad emoji`() = runTest {
        reactionHandler().handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "text").put("at", 4)))
        whenever(sender.resolve(PEER)).thenReturn(null)
        reactionHandler().handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "👍").put("at", 4)))

        assertTrue(database.messageDao().getReactions("local-$MSG").isEmpty())
        assertEquals(0, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `reaction should park a frame whose target has not arrived`() = runTest {
        reactionHandler().handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "later").put("from", PEER).put("emoji", "👍").put("at", 4)))

        assertEquals(1, database.messageDao().countPendingOps(DIRECT, PEER))
    }

    @Test
    fun `reaction and edit frames from the organisation of a whistle thread write no reaction and park no op`() = runTest {
        // The thread rebind moves no reactor or actor DID because none can exist: the resolver takes no whistle sender
        val org = "did:key:zOrg"
        val messages: MessageRepository = mock()
        val whistle = conversation(ConversationType.WHISTLE)
        whenever(messages.findConversationByParticipantDid(org)).thenReturn(whistle)
        val resolver = ControlFrameSender(messages, mock())
        val reaction = reactionHandler(resolver)
        val edit = IncomingMessageEditHandler(resolver, repository)

        // A target that is stored, and one that has not arrived (which would be parked)
        reaction.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "👍").put("at", 4), from = org))
        reaction.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", "later").put("from", org).put("emoji", "👍").put("at", 4), from = org))
        edit.handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", MSG).put("at", 3).put("text", "changed"), from = org))
        edit.handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", "later").put("at", 3).put("text", "changed"), from = org))

        assertTrue(database.messageDao().getReactions("local-$MSG").isEmpty())
        assertEquals(0, database.messageDao().countPendingOps(DIRECT, org))
        assertEquals("original", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
    }

    // message-edit

    @Test
    fun `message-edit should edit once and twice alike`() = runTest {
        val handler = IncomingMessageEditHandler(sender, repository)
        val message = frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", MSG).put("at", 3).put("text", "changed"))

        handler.handleMessage(message)
        handler.handleMessage(message)

        val row = checkNotNull(database.messageDao().findBySenderAndWireId(PEER, MSG))
        assertEquals("changed", row.content)
        assertEquals(3L, row.editedAt)
    }

    @Test
    fun `message-edit should drop an empty text and an unresolved sender`() = runTest {
        IncomingMessageEditHandler(sender, repository).handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", MSG).put("at", 3).put("text", "")))
        whenever(sender.resolve(PEER)).thenReturn(null)
        IncomingMessageEditHandler(sender, repository).handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", MSG).put("at", 3).put("text", "changed")))

        assertEquals("original", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
        assertNull(database.messageDao().findBySenderAndWireId(PEER, MSG)?.editedAt)
    }

    // message-delete

    private fun deletion(): MessageDeletionRepository = mock<MessageDeletionRepository>().also {
        runBlocking { whenever(it.applyDelete(any(), any(), any())).thenReturn(RemoteDeleteResult(0, 0)) }
    }

    @Test
    fun `message-delete should hand the proven sender and the ids to the repository`() = runTest {
        val repo = deletion()

        IncomingMessageDeleteHandler(sender, repo).handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", JSONArray().put(MSG).put("bad id").put(MSG).put("other"))))

        verify(repo).applyDelete(DIRECT, PEER, listOf(MSG, "other"))
    }

    @Test
    fun `message-delete should drop an unreadable body, an unresolved sender and a frame of another type`() = runTest {
        val repo = deletion()
        val handler = IncomingMessageDeleteHandler(sender, repo)

        handler.handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject()))
        handler.handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", JSONArray().put("bad id"))))
        handler.handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", "not an array")))
        handler.handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("ids", JSONArray().put(MSG))))
        handler.handleMessage("not json")
        whenever(sender.resolve(PEER)).thenReturn(null)
        handler.handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", JSONArray().put(MSG))))

        verify(repo, never()).applyDelete(any(), any(), any())
    }

    @Test
    fun `message-delete should let a database failure out so the journal retries`() = runTest {
        val repo: MessageDeletionRepository = mock()
        whenever(repo.applyDelete(any(), any(), any())).thenThrow(IllegalStateException("disk"))

        assertThrows(IllegalStateException::class.java) {
            runBlocking { IncomingMessageDeleteHandler(sender, repo).handleMessage(frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", JSONArray().put(MSG)))) }
        }
    }

    @Test
    fun `message-delete should remove the message of the sender and nothing else, once and twice alike`() = runTest {
        val real = com.nyx.nyxchat.data.repository.MessageDeletionRepositoryImpl(
            database.messageDao(),
            database.attachmentDao(),
            database.conversationDao(),
            database.groupMemberDao(),
            database.messageControlOutboxDao(),
            mock(),
            InlineTransactionRunner,
            com.nyx.nyxchat.domain.storage.StorageClock { NOW },
            deleteFiles = {},
            clearDecrypted = {},
            removePacked = {},
            deleteBlobs = {},
        )
        val handler = IncomingMessageDeleteHandler(sender, real)
        val message = frame(MessageDeleteCodec.TYPE_MESSAGE_DELETE, JSONObject().put("ids", JSONArray().put(MSG)))

        handler.handleMessage(message)
        handler.handleMessage(message)

        assertNull(database.messageDao().findBySenderAndWireId(PEER, MSG))
        assertTrue(database.messageDao().isTombstoned(PEER, MSG, NOW))
    }

    // contact-confirm

    @Test
    fun `contact-confirm should reach the verification only from a direct chat peer`() = runTest {
        val verification: ContactVerificationRepository = mock()
        whenever(verification.applyContactConfirm(any(), any(), any(), any())).thenReturn(true)
        val handler = IncomingContactConfirmHandler(sender, verification)
        val proof = ByteArray(32) { it.toByte() }
        val message = frame(ContactConfirmCodec.TYPE_CONTACT_CONFIRM, ContactConfirmCodec.body(proof))

        handler.handleMessage(message)
        verify(verification).applyContactConfirm(eq(DIRECT), eq(PEER), eq(OUR), any())

        whenever(sender.resolve(PEER)).thenReturn(ControlFrameSender.Resolved(conversation(ConversationType.GROUP), OUR))
        handler.handleMessage(message)
        whenever(sender.resolve(PEER)).thenReturn(null)
        handler.handleMessage(message)
        handler.handleMessage(frame(ContactConfirmCodec.TYPE_CONTACT_CONFIRM, JSONObject().put("proof", "short")))

        verify(verification, org.mockito.kotlin.times(1)).applyContactConfirm(any(), any(), any(), any())
    }

    // contact-merge

    @Test
    fun `contact-merge should reach the verification only from a direct chat peer`() = runTest {
        val verification: ContactVerificationRepository = mock()
        whenever(verification.applyContactMerge(any(), any(), any(), any())).thenReturn(true)
        val handler = IncomingContactMergeHandler(sender, verification)
        val message = frame(ContactMergeCodec.TYPE_CONTACT_MERGE, ContactMergeCodec.body(ContactMerge("did:new-a", "did:new-b", ByteArray(32) { it.toByte() })))

        handler.handleMessage(message)
        verify(verification).applyContactMerge(eq(DIRECT), eq(PEER), eq(OUR), any())

        whenever(sender.resolve(PEER)).thenReturn(ControlFrameSender.Resolved(conversation(ConversationType.GROUP), OUR))
        handler.handleMessage(message)
        whenever(sender.resolve(PEER)).thenReturn(null)
        handler.handleMessage(message)
        handler.handleMessage(frame(ContactMergeCodec.TYPE_CONTACT_MERGE, JSONObject().put("did_new_self", "x")))

        verify(verification, org.mockito.kotlin.times(1)).applyContactMerge(any(), any(), any(), any())
    }

    // the one registered handler

    @Test
    fun `the relay is told whether the frame started a call that is new here, or took a message away`() = runTest {
        val messageDelete: IncomingMessageDeleteHandler = mock()
        whenever(messageDelete.handleMessage("{}")).thenReturn(true)
        val groupCall: IncomingGroupCallHandler = mock()
        val staleList: com.nyx.nyxchat.domain.sync.StaleListHandler = mock()
        whenever(groupCall.handleMessage("{}")).thenReturn(true)

        IncomingControlFrameHandler(mock(), mock(), mock(), mock(), messageDelete, mock(), mock(), mock(), mock(), mock(), groupCall, mock(), mock(), mock(), staleList).handleMessage("{}")

        verify(staleList).handleMessage("{}", true, true)
    }

    @Test
    fun `the control handler should route each frame to its own handler`() = runTest {
        val verification: ContactVerificationRepository = mock()
        whenever(verification.applyContactConfirm(any(), any(), any(), any())).thenReturn(true)
        val all = IncomingControlFrameHandler(
            IncomingChatTimerHandler(sender, repository),
            reactionHandler(),
            IncomingPinHandler(sender, repository),
            IncomingMessageEditHandler(sender, repository),
            IncomingMessageDeleteHandler(sender, deletion()),
            IncomingChatDeleteHandler(sender, mock(), mock(), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)),
            IncomingContactConfirmHandler(sender, verification),
            IncomingContactMergeHandler(sender, verification),
            IncomingProfileHandler(sender, repository),
            IncomingGroupInfoHandler(sender, repository, mock()),
            IncomingGroupCallHandler(sender, mock(), mock(), mock(), mock(), mock(), com.nyx.nyxchat.domain.storage.StorageClock { 0L }),
            IncomingDevicesHandler(sender, mock()),
            IncomingSpareHandler(sender, mock()),
            IncomingSyncHandler(mock()),
            com.nyx.nyxchat.data.sync.StaleListRelay(mock(), mock(), mock(), sender, mock(), com.nyx.nyxchat.domain.storage.StorageClock { 0L }, com.nyx.nyxchat.data.sync.SyncRoutes.LinkPair) { mock() },
        )

        all.handleMessage(frame(ChatTimerCodec.TYPE_CHAT_TIMER, JSONObject().put("secs", 60).put("rev", 1)))
        all.handleMessage(frame(ReactionCodec.TYPE_REACTION, JSONObject().put("id", MSG).put("from", PEER).put("emoji", "👍").put("at", 1)))
        all.handleMessage(frame(MessageEditCodec.TYPE_MESSAGE_EDIT, JSONObject().put("id", MSG).put("at", 1).put("text", "changed")))

        assertEquals(60 to 1L, disappear())
        assertEquals(1, database.messageDao().getReactions("local-$MSG").size)
        assertEquals("changed", database.messageDao().findBySenderAndWireId(PEER, MSG)?.content)
    }

    // who a frame resolves to

    @Test
    fun `the resolver should take a direct peer, a group member and refuse a whistle, an unknown sender and our own DID`() = runTest {
        val messages: MessageRepository = mock()
        val groups: GroupRepository = mock()
        val resolver = ControlFrameSender(messages, groups)
        val direct = conversation()
        whenever(messages.findConversationByParticipantDid(PEER)).thenReturn(direct)
        assertEquals(DIRECT, resolver.resolve(PEER)?.conversation?.id)
        assertEquals(OUR, resolver.resolve(PEER)?.ourDid)

        whenever(messages.findConversationByParticipantDid(OUR)).thenReturn(direct)
        assertNull("our own DID is never a sender", resolver.resolve(OUR))

        val whistle = conversation(ConversationType.WHISTLE)
        whenever(messages.findConversationByParticipantDid("did:key:zOrg")).thenReturn(whistle)
        assertNull(resolver.resolve("did:key:zOrg"))

        assertNull(resolver.resolve("did:key:zStranger"))

        whenever(messages.getConversationById(DIRECT)).thenReturn(direct)
        assertEquals("our own device resolves with our DID", OUR, resolver.resolveOwn(OUR, DIRECT)?.ourDid)
        assertNull("our own device is not a peer", resolver.resolveOwn(PEER, DIRECT))
        assertNull("our own device names a chat that is not there", resolver.resolveOwn(OUR, "gone"))

        val group = conversation(ConversationType.GROUP).copy(id = "group-1")
        whenever(groups.findGroupIdByMemberDid("did:key:zMember")).thenReturn("group-1")
        whenever(messages.getConversationById("group-1")).thenReturn(group)
        whenever(groups.getOurGroupDid("group-1")).thenReturn("did:key:zOurGroup")
        assertEquals("group-1", resolver.resolve("did:key:zMember")?.conversation?.id)
        assertEquals("did:key:zOurGroup", resolver.resolve("did:key:zMember")?.ourDid)
    }
}
