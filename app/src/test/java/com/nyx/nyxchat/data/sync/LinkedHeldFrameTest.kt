package com.nyx.nyxchat.data.sync

import androidx.room.Room
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.repository.PendingGroupFrames
import com.nyx.nyxchat.data.websocket.InboundMessageJson
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.IncomingStore
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** A group message that reached the main device before the roster naming its sender, followed to the linked device at Maximum. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkedHeldFrameTest {

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val GROUP = "group-1"
        const val OUR_DID = "did:peer:our-in-group"
        const val SENDER = "did:peer:new-member"
        const val MESSAGE = "5f0b1c52-6a39-4f5e-9d0b-7c2d4a1e8b11"
    }

    private val perChat = object : SyncRoutes {
        override fun perConversation() = true
        override suspend fun pairOf(device: OwnDeviceEntity, conversationId: String): Pair<String, String>? = null
        override suspend fun conversationOf(from: String, to: String): String? = null
    }

    private val databases = mutableListOf<TestAppDatabase>()

    /** The chat handler and the kept group frames of one device, over its own rows. */
    private inner class Device(staleList: (Device) -> StaleListHandler, lateness: () -> SyncStore = { mock() }) {
        val database: TestAppDatabase = Executor { it.run() }.let { direct ->
            Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(direct)
                .setTransactionExecutor(direct)
                .build()
        }.also(databases::add)

        val messages: MessageRepository = mock {
            onBlocking { getConversationById(any()) } doSuspendableAnswer { call ->
                database.conversationDao().getConversationById(call.getArgument(0))?.let(ConversationMapper::toDomainModel)
            }
            onBlocking { saveIncomingMessage(any()) } doSuspendableAnswer { call ->
                database.messageDao().insertMessage(MessageMapper.toEntity(call.getArgument<Message>(0)))
                IncomingStore.STORED
            }
            onBlocking { isTombstoned(any(), any()) } doSuspendableAnswer { false }
        }
        val groups: GroupRepository = mock {
            onBlocking { findGroupIdByMemberDid(any()) } doSuspendableAnswer { call ->
                database.groupMemberDao().findAllRowsByGroupDid(call.getArgument(0)).firstOrNull { !it.isSelf }?.groupId
            }
            onBlocking { getOurGroupDid(any()) } doSuspendableAnswer { call -> database.groupMemberDao().getOurGroupDid(call.getArgument(0)) }
        }
        val kept: PendingGroupFrames = PendingGroupFrames(
            database.groupPendingFrameDao(),
            database.groupMemberDao(),
            messages,
            { chat },
            { mock() },
            { mock() },
            { staleList(this) },
            { lateness() },
        ) { NOW }
        val chat: IncomingChatMessageHandler = IncomingChatMessageHandler(messages, groups, mock(), mock(), kept)

        suspend fun joinGroup(unread: Int = 0) {
            database.conversationDao().insertConversation(
                ConversationEntity(id = GROUP, displayName = null, participants = "[]", unreadCount = unread, timestamp = 0, type = ConversationType.GROUP.name, status = ConversationStatus.ACTIVE.name),
            )
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, OUR_DID, "me", isSelf = true, addedAt = 1))
        }

        /** What a roster that adds the sender does. */
        suspend fun takeRoster() {
            database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, SENDER, "them", addedAt = 2))
            kept.release(GROUP)
        }
    }

    private fun relayOf(device: Device): StaleListHandler {
        val dao = device.database.deviceDao()
        val directory = DeviceDirectory(dao)
        val outbox = SyncOutbox(dao, directory, RecordingStore(), RecordingWire(), perChat) { NOW }
        return StaleListRelay(
            directory,
            dao,
            outbox,
            ControlFrameSender(device.messages, device.groups),
            device.database.messageControlOutboxDao(),
            StorageClock { NOW },
            perChat,
        ) { mock() }
    }

    private val notifier: IncomingNotifier = mock()

    /** A linked device in the group, with the main device on its link pair. */
    private suspend fun linkedDevice(unread: Int = 0): Pair<Device, SyncApplier> {
        lateinit var store: RoomSyncStore
        val linked = Device(::relayOf) { store }
        val dao = linked.database.deviceDao()
        store = RoomSyncStore(
            linked.database.conversationDao(), linked.database.messageDao(), linked.database.groupMemberDao(), linked.database.accountDao(),
            linked.messages, mock(), mock(), mock(), dagger.Lazy { mock() }, dagger.Lazy { linked.chat }, dagger.Lazy { mock() },
            dagger.Lazy { mock() }, dagger.Lazy { mock() }, { NOW }, mock(), notifier, dagger.Lazy { mock() }, mock(), mock(), mock(), mock(),
        )
        linked.joinGroup(unread)
        dao.putOwnDevice(OwnDeviceEntity("phone", "Phone", "android", main = true, "did:peer:link-laptop", "did:peer:link-main"))
        return linked to SyncApplier(dao, DeviceDirectory(dao), store, perChat, others = { _, _ -> })
    }

    private suspend fun SyncApplier.take(items: List<JSONObject>) = apply("did:peer:link-main", "did:peer:link-laptop", JSONObject().put("items", JSONArray(items)))

    @After
    fun tearDown() {
        databases.forEach { it.close() }
    }

    @Test
    fun `a message held for its roster on the main device is filed on the linked device once the roster reaches it too`() = runTest {
        val main = Device(::relayOf)
        main.joinGroup()
        main.database.deviceDao().putOwnDevice(OwnDeviceEntity("laptop", "Laptop", "desktop", main = false, "did:peer:link-main", "did:peer:link-laptop"))
        // Something is unread in the chat once the message is in: an hour old, it is late on the linked device
        val (linked, applier) = linkedDevice(unread = 1)
        val frame = InboundMessageJson.render(
            InboundMessageJson.build(MESSAGE, DidCommTypes.CHAT_MESSAGE, SENDER, listOf(OUR_DID), "hello", NOW - 3_600_000, InboundChannel.RATCHET, sentAt = null),
        )

        // The main device: the message comes before the roster and is kept, then the roster releases it
        main.chat.handleMessage(frame)
        main.takeRoster()

        // The linked device takes what was queued for it, then the roster
        applier.take(main.database.deviceDao().syncItemsOf("laptop").map { JSONObject(it.item) })
        verifyNoInteractions(notifier)
        linked.takeRoster()

        assertEquals(GROUP, linked.database.messageDao().findBySenderAndWireId(SENDER, MESSAGE)?.conversationId)
        verify(notifier).notifyLate(NotificationKind.CHAT)
    }

    @Test
    fun `a late message of a member who left is dropped, not kept`() = runTest {
        val (linked, applier) = linkedDevice()
        linked.database.groupMemberDao().insertMember(GroupMemberEntity(GROUP, SENDER, "them", addedAt = 2, leftAt = 3))
        val inner = JSONObject().put("id", MESSAGE).put("type", DidCommTypes.CHAT_MESSAGE).put("body", "hello")

        applier.take(listOf(SyncWire.encode(SyncItem.Recv(GROUP, SENDER, NOW, inner.toString()))))

        assertEquals(0, linked.database.groupPendingFrameDao().count(GROUP))
    }
}
