package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomRemovalStateTest {

    private lateinit var database: TestAppDatabase
    private lateinit var state: RoomRemovalState

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
        state = RoomRemovalState(database.deviceDao(), database.messageControlOutboxDao(), DeviceDirectory(database.deviceDao()))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a linked device that answered and gave no closing cannot be cut off`() = runTest {
        suspend fun device(id: String, name: String, main: Boolean = false) = database.deviceDao().putOwnDevice(OwnDeviceEntity(id, name, "desktop", main, linkOurDid = "did:peer:ours-$id", linkPeerDid = "did:peer:theirs-$id"))
        device("main", "Phone", main = true)
        device("old", "Laptop")
        device("new", "Desk")
        device("says", "Tablet")
        device("scanned", "")
        database.deviceDao().putClosing(DeviceClosingEntity("did:peer:new", "new", "did:peer:root", ByteArray(64), account = false))

        // It said at linking that it gives them, and has not been asked yet
        val book = RoomDeviceBook(database.deviceDao(), database.transactionRunner())
        book.noteGivesClosings("says")

        assertEquals(setOf("old"), state.observeUncuttable().first())
    }

    @Test
    fun `a contact not told of a removal counts once, whatever devices it has`() = runTest {
        suspend fun chat(id: String) = database.conversationDao()
            .insertConversation(ConversationEntity(id = id, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        suspend fun owe(chat: String, recipient: String, removal: Int) = database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, chat, "", "", recipient, 1, "{}", removal))
        for (id in listOf("c1", "c2", "c3")) chat(id)
        database.deviceDao().putDevice(DeviceEntity("did:peer:their-tablet", "did:peer:their-root", ByteArray(32)))
        owe("c1", "did:peer:their-root", RemovalTelling.QUIET)
        owe("c1", "did:peer:their-tablet", RemovalTelling.AT_ONCE)
        owe("c2", "did:peer:another", RemovalTelling.AT_ONCE)
        // A list of a linking is not news of a removal
        owe("c3", "did:peer:third", RemovalTelling.NONE)

        assertEquals(2, state.observeUntold().first())
    }
}
