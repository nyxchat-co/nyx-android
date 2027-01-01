package com.nyx.nyxchat.data.sync

import androidx.room.Room
import androidx.room.withTransaction
import com.nyx.nyxchat.data.attachments.media.AvatarMaker
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.AccountAvatarEntity
import com.nyx.nyxchat.data.local.database.entity.ContactPictureEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.ChatDeleteCodec
import com.nyx.nyxchat.domain.control.ChatTimerCodec
import com.nyx.nyxchat.domain.control.InboundSync
import com.nyx.nyxchat.domain.control.MessageDeleteCodec
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.control.PinCodec
import com.nyx.nyxchat.domain.control.ReactionCodec
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.MainDeviceLevel
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomSyncStoreTest {

    private companion object {
        const val OUR = "did:peer:our"
        const val PEER = "did:peer:peer"
        const val ID = "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"
        const val NOW = 1_800_000_000_000L
    }

    private lateinit var database: TestAppDatabase
    private lateinit var store: RoomSyncStore
    private val messages: MessageRepository = mock()
    private val deletions: MessageDeletionRepository = mock()
    private val contacts: ContactRepository = mock()
    private val notifications: IncomingNotificationsClearer = mock()
    private val level: SetPrivacyLevelUseCase = mock()
    private val chatHandler: IncomingChatMessageHandler = mock()
    private val attachmentHandler: IncomingAttachmentMessageHandler = mock()
    private val groupHandler: IncomingGroupMessageHandler = mock()
    private val controlHandler: IncomingControlFrameHandler = mock()
    private val mainLevel: MainDeviceLevel = mock()
    private val notifier: IncomingNotifier = mock()
    private val controlOutbox: ControlOutboxRepository = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = database.withTransaction { block() }
    }

    /** What happens here while a picture is made anew. */
    private var duringPicture: suspend () -> Unit = {}

    /** Makes a picture anew by adding a byte, and refuses an empty one. */
    private val avatarMaker = object : AvatarMaker {
        override fun make(source: InputStream, sizeHint: Long?): ByteArray? {
            runBlocking { duringPicture() }
            return source.readBytes().takeIf { it.isNotEmpty() }?.let { it + 7 }
        }
    }
    private val conversation = Conversation(
        "c1", null,
        listOf(Participant(OUR, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false)),
        null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
    )

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        database.conversationDao().insertConversation(ConversationMapper.toEntity(conversation))
        whenever(level.level).thenReturn(PrivacyLevel.TOR)
        whenever(level.takeOver(any())).thenReturn(PrivacyLevelResult.APPLIED)
        store = RoomSyncStore(
            database.conversationDao(), database.messageDao(), database.groupMemberDao(), database.accountDao(),
            messages, deletions, contacts, notifications, dagger.Lazy { level }, dagger.Lazy { chatHandler }, dagger.Lazy { attachmentHandler },
            dagger.Lazy { groupHandler }, dagger.Lazy { controlHandler },
            { NOW }, mainLevel, notifier, dagger.Lazy { controlOutbox },
            database.avatarDao(), database.contactPictureDao(), avatarMaker, transaction,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun inner(body: String = "hello", type: String = DidCommTypes.CHAT_MESSAGE) = JSONObject().put("id", ID).put("type", type).put("body", body).put("created_time", NOW - 5)

    private suspend fun received(id: String, at: Long, ttl: Int? = null, wireId: String = "wire-$id", from: String = PEER) {
        val message = Message.createTextMessage("c1", from, "hi").copy(id = id, wireId = wireId, wireSenderId = from, timestamp = at, status = MessageStatus.DELIVERED, ttlSecs = ttl)
        database.messageDao().insertNewMessage(MessageMapper.toEntity(message))
        database.conversationDao().incrementUnreadCount("c1", false)
    }

    private val sentTypes = listOf(
        DidCommTypes.CHAT_MESSAGE to "chat",
        DidCommTypes.ATTACHMENT to "attachment",
        DidCommTypes.GROUP_LEAVE to "group",
        DidCommTypes.GCALL_START to "control",
        ReactionCodec.TYPE_REACTION to "control",
        PinCodec.TYPE_PIN to "control",
        MessageEditCodec.TYPE_MESSAGE_EDIT to "control",
        MessageDeleteCodec.TYPE_MESSAGE_DELETE to "control",
        ChatDeleteCodec.TYPE_CHAT_DELETE to "control",
        ChatTimerCodec.TYPE_CHAT_TIMER to "control",
    )

    private suspend fun handedTo(route: String): JSONObject {
        val captor = argumentCaptor<String>()
        when (route) {
            "chat" -> verify(chatHandler).handleMessage(captor.capture())
            "attachment" -> verify(attachmentHandler).handleMessage(captor.capture())
            "group" -> verify(groupHandler).handleMessage(captor.capture())
            else -> verify(controlHandler).handleMessage(captor.capture())
        }
        return JSONObject(captor.firstValue)
    }

    @Test
    fun `a sent item of each type goes to the handler of its type as ours, from our DID in the chat`() = runTest {
        for ((type, route) in sentTypes) {
            clearInvocations(chatHandler, attachmentHandler, groupHandler, controlHandler)

            assertTrue(type, store.storeSent("c1", inner(type = type), NOW - 2))

            val document = handedTo(route)
            assertEquals(type, OUR, document.getString("from"))
            assertEquals(type, "c1", document.getString("sync_conv"))
            assertEquals(type, NOW - 5, document.getLong("received_at"))
            assertEquals(type, NOW - 2, document.getLong("sync_sent_at"))
        }
    }

    @Test
    fun `a note's sent item is filed in this device's own note as ours, which is what keeps it from going back out`() = runTest {
        val note = Conversation.noteToSelf(id = "note-1", updatedAt = 1L)
        database.conversationDao().insertConversation(ConversationMapper.toEntity(note))
        whenever(messages.getOrCreateNoteToSelf()).thenReturn(note)

        assertTrue(store.storeSent(Conversation.NOTE_TO_SELF_SYNC_ID, inner()))

        val document = handedTo("chat")
        assertEquals(Conversation.NOTE_TO_SELF_USER_ID, document.getString("from"))
        assertEquals("note-1", document.getString("sync_conv"))
    }

    @Test
    fun `a delete for the note's sync id removes the messages from this device's own note`() = runTest {
        val note = Conversation.noteToSelf(id = "note-1", updatedAt = 1L)
        database.conversationDao().insertConversation(ConversationMapper.toEntity(note))
        whenever(messages.getOrCreateNoteToSelf()).thenReturn(note)
        database.messageDao().insertNewMessage(MessageMapper.toEntity(Message.createTextMessage("note-1", Conversation.NOTE_TO_SELF_USER_ID, "x").copy(id = "n1", wireId = "wire-n1", timestamp = NOW)))
        whenever(deletions.deleteForMe(any(), any())).thenReturn(DeleteForMeResult(1, 0))

        store.deleteLocal(Conversation.NOTE_TO_SELF_SYNC_ID, listOf("wire-n1"))

        verify(deletions).deleteForMe("note-1", listOf("n1"))
    }

    @Test
    fun `a sent item of a type no handler takes, or for no chat, goes nowhere`() = runTest {
        assertEquals(false, store.storeSent("c1", inner(type = "https://didcomm.org/navia/1.0/devices")))
        assertEquals(false, store.storeSent("nope", inner()))

        verifyNoInteractions(chatHandler, attachmentHandler, groupHandler, controlHandler)
    }

    @Test
    fun `a relayed message goes to its handler from the sender and carries no mark of our own device`() = runTest {
        store.deliverReceived("c1", PEER, NOW, inner(type = ReactionCodec.TYPE_REACTION))

        val document = handedTo("control")
        assertEquals(PEER, document.getString("from"))
        assertTrue(!document.has("sync_conv"))
    }

    @Test
    fun `a read clears what was unread up to its time and starts the disappearing timers there`() = runTest {
        received("m1", NOW - 20, ttl = 60)
        received("m2", NOW - 10)
        received("m3", NOW + 10)

        store.markRead("c1", NOW, emptyList())

        val m1 = database.messageDao().getMessageById("m1")!!
        assertEquals("READ", m1.status)
        assertEquals(NOW + 60_000, m1.expiresAt)
        assertEquals("READ", database.messageDao().getMessageById("m2")!!.status)
        assertTrue(database.messageDao().getMessageById("m3")!!.status != "READ")
        assertEquals(1, database.conversationDao().getConversationById("c1")!!.unreadCount)
    }

    @Test
    fun `a read marks the messages it names whatever their time here, and no other after it`() = runTest {
        received("m1", NOW + 60_000, ttl = 60)
        received("m2", NOW + 100)

        store.markRead("c1", NOW, listOf("wire-m1", "wire-gone"))

        val named = database.messageDao().getMessageById("m1")!!
        assertEquals("READ" to NOW + 60_000, named.status to named.expiresAt)
        assertEquals("DELIVERED", database.messageDao().getMessageById("m2")!!.status)
        assertEquals(1, database.conversationDao().getConversationById("c1")!!.unreadCount)
    }

    @Test
    fun `an id that a member took from another member's message, or from ours, marks nothing of anyone else`() = runTest {
        received("theirs", NOW + 100, wireId = "taken")
        received("copy", NOW + 200, wireId = "taken", from = "did:peer:other")
        val ours = Message.createTextMessage("c1", OUR, "hello").copy(id = "ours", wireId = "ours", timestamp = NOW + 300, status = MessageStatus.SENT)
        database.messageDao().insertNewMessage(MessageMapper.toEntity(ours))
        received("copy of ours", NOW + 400, wireId = "ours")

        store.markRead("c1", NOW, listOf("taken", "ours"))

        val statuses = listOf("theirs", "copy", "ours", "copy of ours").associateWith { database.messageDao().getMessageById(it)!!.status }
        assertEquals(mapOf("theirs" to "DELIVERED", "copy" to "DELIVERED", "ours" to "SENT", "copy of ours" to "READ"), statuses)
    }

    @Test
    fun `a read that names no message reaches past its time for the one nearest to it at most`() = runTest {
        val table = listOf(
            Triple("the nearest of two after it", listOf(900L, 1_900L), listOf("m0")),
            Triple("one before it is nearer", listOf(-100L, 900L), listOf("m0")),
            Triple("one before it is further", listOf(-2_000L, 900L), listOf("m0", "m1")),
            Triple("none is within three seconds", listOf(3_001L), emptyList()),
        )
        for ((why, offsets, read) in table) {
            database.messageDao().deleteMessagesForConversation("c1")
            offsets.forEachIndexed { index, offset -> received("m$index", NOW + offset) }

            store.markRead("c1", NOW, null)

            assertEquals(why, read, offsets.indices.map { "m$it" }.filter { database.messageDao().getMessageById(it)!!.status == "READ" })
        }
    }

    @Test
    fun `what we wrote on another device does not hold the unread count up after a read there`() = runTest {
        received("m1", NOW - 20)
        val ours = Message.createTextMessage("c1", OUR, "hello").copy(id = "m2", wireId = "wire-m2", timestamp = NOW - 10, status = MessageStatus.SENT)
        database.messageDao().insertNewMessage(MessageMapper.toEntity(ours))

        store.markRead("c1", NOW - 20, emptyList())

        assertEquals(0, database.conversationDao().getConversationById("c1")!!.unreadCount)
        assertEquals("SENT", database.messageDao().getMessageById("m2")!!.status)
    }

    @Test
    fun `a read takes the by-hand unread mark of the chat back`() = runTest {
        database.conversationDao().setMarkedUnread(listOf("c1"), true)

        store.markRead("c1", NOW, emptyList())

        assertTrue(!database.conversationDao().getConversationById("c1")!!.markedUnread)
    }

    @Test
    fun `a relayed group roster goes to the group handler`() = runTest {
        store.deliverReceived("c1", PEER, NOW, inner(type = DidCommTypes.GROUP_MEMBERS))

        assertEquals(PEER, handedTo("group").getString("from"))
    }

    @Test
    fun `a relayed call start goes to its handler with the time the main device received it, which its ring is counted from`() = runTest {
        store.deliverReceived("c1", PEER, NOW - 30_000, inner(body = """{"call":"c-1"}""", type = DidCommTypes.GCALL_START))

        val handed = handedTo("control")
        assertEquals("c-1", handed.getJSONObject("body").getString("call"))
        assertEquals(NOW - 30_000, InboundReceivedAt.timestampOf(handed, NOW))
    }

    @Test
    fun `the relayed name and picture of a person or a group go to their handlers from who sent them`() = runTest {
        for (type in listOf(DidCommTypes.PROFILE, DidCommTypes.GROUP_INFO)) {
            clearInvocations(controlHandler)
            store.deliverReceived("c1", PEER, NOW, inner(body = """{"name":{"rev":2,"value":"Ana"}}""", type = type))

            assertEquals(type, listOf(type, PEER), handedTo("control").let { listOf(it.getString("type"), it.getString("from")) })
        }
    }

    @Test
    fun `a relayed message of a type that is no message between two people is dropped`() = runTest {
        for (type in listOf(DidCommTypes.GROUP_LEAVE, DidCommTypes.GROUP_REMOVE, DidCommTypes.GCALL_END, ChatDeleteCodec.TYPE_CHAT_DELETE)) {
            store.deliverReceived("c1", PEER, NOW, inner(type = type))
        }
        store.deliverReceived("c1", PEER, NOW, inner(type = ChatTimerCodec.TYPE_CHAT_TIMER))

        verify(groupHandler, never()).handleMessage(any())
        verify(chatHandler, never()).handleMessage(any())
        verify(controlHandler, times(1)).handleMessage(any())
    }

    @Test
    fun `a read that leaves nothing unread takes the chat notifications back`() = runTest {
        received("m1", NOW - 20)

        store.markRead("c1", NOW, emptyList())

        verify(notifications).clearIncoming(any())
    }

    @Test
    fun `a chat state is applied through the repositories that re-advertise, and only where it differs`() = runTest {
        store.applyConv(SyncItem.Conv("c1", 1, muteUntil = Long.MAX_VALUE, pinned = true, archived = false, blocked = true, nickname = "Ana"))

        verify(messages).setConversationMuted("c1", Long.MAX_VALUE)
        verify(messages).setConversationBlocked("c1", true)
        verify(messages).setConversationsPinned(listOf("c1"), true)
        verify(messages, never()).setConversationsArchived(any(), any())
        verify(contacts).setNickname("c1", "Ana")
    }

    @Test
    fun `a name is taken without owing it to peers, and a level no higher than ours is handed over too, for a raise that is kept`() = runTest {
        whenever(level.takeOver(any())).thenReturn(PrivacyLevelResult.APPLIED)

        whenever(controlOutbox.takeDisplayName("Bea", 7)).thenReturn(true)
        assertTrue(store.setDisplayName("Bea", 7))
        store.applySettings(SyncItem.Settings(1, null, "standard"))
        // Whether it is in force and stored is the follower's answer: ours may be a guess or a raise that was never written
        verify(level).takeOver(eq(PrivacyLevel.STANDARD))
        store.applySettings(SyncItem.Settings(2, null, null))

        verifyNoMoreInteractions(level)
    }

    @Test
    fun `the level of the main device is kept by its name and taken over unless a newer one is held`() = runTest {
        whenever(mainLevel.remember(PrivacyLevel.MAXIMUM, 2)).thenReturn(true)

        store.takeMainLevel("nonsense", 1)
        store.takeMainLevel("maximum", 2)
        store.takeMainLevel("tor", 1)

        verify(mainLevel).remember(PrivacyLevel.MAXIMUM, 2)
        verify(mainLevel).remember(PrivacyLevel.TOR, 1)
        verifyNoMoreInteractions(mainLevel)
        verify(level).takeOver(PrivacyLevel.MAXIMUM)
        verify(level, never()).takeOver(PrivacyLevel.TOR)
    }

    @Test
    fun `the middle level is read by an iPhone's name for it as well, and an unknown name is refused`() = runTest {
        whenever(level.level).thenReturn(PrivacyLevel.STANDARD)
        whenever(mainLevel.remember(any(), any())).thenReturn(true)
        // The body an iPhone sends, word for word
        val item = SyncWire.parse(JSONObject("""{"items":[{"t":"settings","rev":1798700000000,"level":"medium"}]}""")).single() as SyncItem.Settings

        store.applySettings(item)
        store.takeMainLevel(checkNotNull(item.level), item.rev)
        store.takeMainLevel("middle", item.rev + 1)

        verify(level, times(2)).takeOver(PrivacyLevel.TOR)
        verify(mainLevel).remember(PrivacyLevel.TOR, 1798700000000)
    }

    @Test
    fun `a takeover that did not put the level in force and store it is said, so the frame runs again`() = runTest {
        whenever(mainLevel.remember(PrivacyLevel.MAXIMUM, 2)).thenReturn(true)
        for (result in PrivacyLevelResult.entries) {
            whenever(level.takeOver(PrivacyLevel.MAXIMUM)).thenReturn(result)
            val untaken = result != PrivacyLevelResult.APPLIED && result != PrivacyLevelResult.BELOW_MAIN

            val byItem = runCatching { store.applySettings(SyncItem.Settings(1, null, "maximum")) }.exceptionOrNull()
            val byMain = runCatching { store.takeMainLevel("maximum", 2) }.exceptionOrNull()

            assertEquals("$result", untaken, byItem is LevelNotTaken)
            assertEquals("$result", untaken, byMain is LevelNotTaken)
        }
    }

    @Test
    fun `a raise of the main device under a lower rev than one made here is still taken over, and is the floor`() = runTest {
        val told = StoredMainDeviceLevel(UserPreferences(FakeKeyValueStore()))
        val routes = FakeMediatorRouteRepository().apply { startAt(PrivacyLevel.STANDARD) }
        val sync: SentSync = mock { onBlocking { settingsChanged(anyOrNull(), anyOrNull()) } doReturn 9L }
        val linked: LinkedDevices = mock { onBlocking { isMain() } doReturn false }
        val useCase = SetPrivacyLevelUseCase(routes, mock(), SetStayConnectedUseCase(FakeStayConnectedRepository()), { sync }, { linked }, { told })
        val store = RoomSyncStore(
            database.conversationDao(), database.messageDao(), database.groupMemberDao(), database.accountDao(),
            messages, deletions, contacts, notifications, { useCase }, { chatHandler }, { attachmentHandler },
            { groupHandler }, { controlHandler }, { NOW }, told, notifier, { controlOutbox },
            database.avatarDao(), database.contactPictureDao(), avatarMaker, transaction,
        )
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = OUR, linkPeerDid = PEER))
        useCase(PrivacyLevel.TOR)
        database.deviceDao().putRev(SyncRevEntity(SyncOutbox.SETTINGS_SCOPE, 9))
        val raise = JSONObject().put("t", "settings").put("rev", 8).put("level", "maximum")

        SyncApplier(database.deviceDao(), DeviceDirectory(database.deviceDao()), store) { _, _ -> }.apply(PEER, OUR, JSONObject().put("items", JSONArray(listOf(raise))))

        assertEquals(PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
        assertEquals(PrivacyLevelResult.BELOW_MAIN, useCase(PrivacyLevel.TOR))
    }

    @Test
    fun `a picture saved or removed here while another device's is made anew stays`() = runTest {
        database.accountDao().setDisplayName("Ana")
        database.contactPictureDao().put(ContactPictureEntity("c1", byteArrayOf(9), 1))
        var kept = 0
        val saves = listOf<Pair<String?, suspend () -> Unit>>(
            null to { database.avatarDao().putOwn(AccountAvatarEntity(jpeg = byteArrayOf(8))) },
            null to { database.avatarDao().deleteOwn() },
            "c1" to { database.contactPictureDao().put(ContactPictureEntity("c1", byteArrayOf(8), 20)) },
            "c1" to { database.contactPictureDao().delete("c1") },
        )

        for ((conv, save) in saves) {
            duringPicture = save
            assertNull("$conv", store.applyPicture(SyncItem.Picture(conv, 10, byteArrayOf(1)), keptHere = { kept++ }))
        }
        duringPicture = {}
        assertNull("told of one here meanwhile", store.applyPicture(SyncItem.Picture("c1", 10, byteArrayOf(1)), claim = { false }, keptHere = { kept++ }))
        assertEquals("each one saved or removed here is to be told again", saves.size, kept)

        verifyNoInteractions(controlOutbox)
        verify(contacts, never()).setPicture(any(), anyOrNull())
    }

    @Test
    fun `our picture of another device is taken when only its sharing was switched while it was made anew`() = runTest {
        database.accountDao().setDisplayName("Ana")
        database.avatarDao().putOwn(AccountAvatarEntity(jpeg = byteArrayOf(9)))
        duringPicture = { database.accountDao().setAvatarRev(20) }

        assertNotNull(store.applyPicture(SyncItem.Picture(null, 10, byteArrayOf(1))))

        verify(controlOutbox).takeAvatar(argThat { contentEquals(byteArrayOf(1, 7)) }, eq(10L))
    }

    @Test
    fun `a linked device's picture cut off as it is queued for the others is queued when the frame runs again`() = runTest {
        val dao = database.deviceDao()
        for (id in listOf("d1", "d2")) dao.putOwnDevice(OwnDeviceEntity(id, id, "android", main = false, linkOurDid = "did:peer:ours-$id", linkPeerDid = "did:peer:link-$id"))
        var cut = true
        // The queueing of a contact's picture asks this first
        val cutOnce = object : SyncStore by store {
            override suspend fun isWhistle(conversationId: String): Boolean {
                if (cut) {
                    cut = false
                    throw IOException()
                }
                return false
            }
        }
        val outbox = SyncOutbox(dao, DeviceDirectory(dao), cutOnce, RecordingWire(), SyncRoutes.LinkPair, mailboxes = MailboxHold(mailbox = { false }) { false }) { NOW }
        val applier = SyncApplier(dao, DeviceDirectory(dao), store, clock = { NOW }, passOn = outbox::passOn) { _, _ -> }
        val frame = SyncWire.body(listOf(SyncItem.Picture("c1", NOW, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1))))

        assertThrows(IOException::class.java) { runBlocking { applier.apply("did:peer:link-d1", "did:peer:ours-d1", frame) } }
        applier.apply("did:peer:link-d1", "did:peer:ours-d1", frame)

        assertEquals(listOf(NOW), dao.syncItemsOf("d2").mapNotNull { SyncWire.parseItem(it.item) as? SyncItem.Picture }.map { it.rev })
    }

    @Test
    fun `a picture of another device is made anew before it is stored, ours for the account and a contact's for a direct chat`() = runTest {
        val own = store.applyPicture(SyncItem.Picture(null, 5, byteArrayOf(1)))
        val contact = store.applyPicture(SyncItem.Picture("c1", 6, byteArrayOf(2)))
        val removed = store.applyPicture(SyncItem.Picture(null, 8, null))
        assertNull("one that cannot be made anew", store.applyPicture(SyncItem.Picture(null, 9, ByteArray(0))))
        assertNull("no such chat", store.applyPicture(SyncItem.Picture("c9", 9, byteArrayOf(3))))

        assertArrayEquals(byteArrayOf(1, 7), own!!.jpeg)
        assertArrayEquals(byteArrayOf(2, 7), contact!!.jpeg)
        assertNull(removed!!.jpeg)
        verify(controlOutbox).takeAvatar(argThat { contentEquals(byteArrayOf(1, 7)) }, eq(5L))
        verify(controlOutbox).takeAvatar(null, 8)
        verify(contacts).setPicture(eq("c1"), argThat { contentEquals(byteArrayOf(2, 7)) })
        verifyNoMoreInteractions(controlOutbox)
        assertNull("a group takes none", store.pictureOf("c9"))
    }

    @Test
    fun `a conv item switches our picture off and never on, owing the contact nothing, and marks the chat unread or read`() = runTest {
        suspend fun row() = database.conversationDao().getConversationById("c1")!!
        fun item(shareAvatar: Boolean?, unread: Boolean?) = SyncItem.Conv("c1", 1, 0, false, false, false, null, shareAvatar, unread)

        store.applyConv(item(shareAvatar = false, unread = true))
        assertEquals(false, row().shareAvatar)
        verify(messages).setConversationsMarkedUnread(listOf("c1"), true)

        store.applyConv(item(shareAvatar = true, unread = null))
        store.applyConv(item(shareAvatar = null, unread = false))

        assertEquals(false, row().shareAvatar)
        verify(messages, times(1)).setConversationsMarkedUnread(any(), any())
        verifyNoInteractions(controlOutbox)
    }

    @Test
    fun `a whistle thread is told apart from a chat`() = runTest {
        database.conversationDao().insertConversation(database.conversationDao().getConversationById("c1")!!.copy(id = "w1", type = "WHISTLE"))

        assertEquals(listOf(true, false, false), listOf("w1", "c1", "gone").map { store.isWhistle(it) })
    }

    @Test
    fun `a delete for me removes the messages the wire ids name`() = runTest {
        received("m1", NOW - 20)
        whenever(deletions.deleteForMe(any(), any())).thenReturn(DeleteForMeResult(1, 0))

        store.deleteLocal("c1", listOf("wire-m1", "unknown"))

        verify(deletions).deleteForMe("c1", listOf("m1"))
    }

    private val tenMinutes = 10L * 60 * 1_000

    private fun relayed(id: String, type: String = DidCommTypes.CHAT_MESSAGE) = JSONObject().put("id", id).put("type", type).put("body", "hello")

    /** The handler files the message as the real one does, unread. */
    private fun filesMessages() = runBlocking {
        doSuspendableAnswer { call ->
            val frame = JSONObject(call.getArgument<String>(0))
            database.messageDao().insertNewMessage(
                MessageEntity(id = frame.getString("id"), wireId = frame.getString("id"), conversationId = "c1", senderId = PEER, content = "hello", timestamp = NOW, status = MessageStatus.DELIVERED.name, type = MessageType.TEXT.name, wireSenderId = PEER),
            )
            Unit
        }.whenever(chatHandler).handleMessage(any())
    }

    @Test
    fun `a message received long ago is marked late, and its chat is told of only when it did not have it`() = runTest {
        filesMessages()

        assertEquals("c1", store.deliverReceived("c1", PEER, NOW - tenMinutes, relayed("late")))
        assertNull("had it already", store.deliverReceived("c1", PEER, NOW - tenMinutes, relayed("late", DidCommTypes.ATTACHMENT)))
        assertNull("fresh", store.deliverReceived("c1", PEER, NOW - InboundSync.LATE_AFTER_MS, relayed("fresh")))

        val handed = argumentCaptor<String>()
        verify(chatHandler, times(2)).handleMessage(handed.capture())
        assertEquals(listOf(true, false), handed.allValues.map { InboundSync.isLate(JSONObject(it)) })
    }

    @Test
    fun `a group call that started long ago is not handed over`() = runTest {
        store.deliverReceived("c1", PEER, NOW - tenMinutes, relayed("g1", DidCommTypes.GCALL_START))
        verify(controlHandler, never()).handleMessage(any())

        store.deliverReceived("c1", PEER, NOW, relayed("g2", DidCommTypes.GCALL_START))
        verify(controlHandler).handleMessage(any())
    }

    @Test
    fun `late messages are told of quietly, at most once in five minutes, and not for a muted, hidden or read chat`() = runTest {
        var now = NOW
        val store = RoomSyncStore(
            database.conversationDao(), database.messageDao(), database.groupMemberDao(), database.accountDao(),
            messages, deletions, contacts, notifications, { level }, { chatHandler }, { attachmentHandler },
            { groupHandler }, { controlHandler }, { now }, mainLevel, notifier, { controlOutbox },
            database.avatarDao(), database.contactPictureDao(), avatarMaker, transaction,
        )
        suspend fun keep(change: (Conversation) -> Conversation) = database.conversationDao().insertConversation(ConversationMapper.toEntity(change(conversation.copy(unreadCount = 1))))

        for (silent in listOf<(Conversation) -> Conversation>({ it.copy(unreadCount = 0) }, { it.copy(mutedUntil = Long.MAX_VALUE) }, { it.copy(isHidden = true) })) {
            keep(silent)
            store.tellOfLate(setOf("c1"))
        }
        verify(notifier, never()).notifyLate(any())

        keep { it }
        store.tellOfLate(setOf("c1"))
        now += 5L * 60 * 1_000 - 1
        store.tellOfLate(setOf("c1"))
        verify(notifier, times(1)).notifyLate(NotificationKind.CHAT)

        now += 1
        store.tellOfLate(setOf("c1"))
        verify(notifier, times(2)).notifyLate(NotificationKind.CHAT)
    }
}
