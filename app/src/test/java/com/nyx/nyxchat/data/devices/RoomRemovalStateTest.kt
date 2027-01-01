package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceClosingEntity
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.RemovalTelling
import com.nyx.nyxchat.domain.devices.HELD_BACK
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
        state = RoomRemovalState(database.deviceDao(), database.messageControlOutboxDao())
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
    fun `a contact not told of a removal counts once, by its root, and a blocked or hidden chat does not`() = runTest {
        suspend fun chat(id: String, blocked: Boolean = false, hidden: Boolean = false) = database.conversationDao().insertConversation(
            ConversationEntity(id = id, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name, blocked = blocked, isHidden = hidden),
        )
        suspend fun owe(chat: String, recipient: String, removal: Int) = database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, chat, "", "", recipient, 1, "{}", removal))
        for (id in listOf("c1", "c2", "c3", "c4")) chat(id)
        chat("blocked", blocked = true)
        chat("hidden", hidden = true)
        for (did in listOf("did:peer:their-tablet", "did:peer:told-computer")) database.deviceDao().putDevice(DeviceEntity(did, "did:peer:their-root", ByteArray(32)))

        owe("c1", "did:peer:their-root", RemovalTelling.QUIET)
        owe("c1", "did:peer:their-tablet", RemovalTelling.AT_ONCE)
        owe("c2", "did:peer:another", RemovalTelling.AT_ONCE)
        // Its root was told: what waits for a computer of theirs that has no session is not a contact to count
        owe("c4", "did:peer:told-computer", RemovalTelling.AT_ONCE)
        // A list of a linking is not news of a removal
        owe("c3", "did:peer:third", RemovalTelling.NONE)
        owe("blocked", "did:peer:fourth", RemovalTelling.AT_ONCE)
        owe("hidden", "did:peer:fifth", RemovalTelling.AT_ONCE)

        assertEquals(2, state.observeUntold().first())
    }

    @Test
    fun `a removal stays open while a closing is held on a mailbox that stands or a row waits`() = runTest {
        database.conversationDao().insertConversation(ConversationEntity(id = "c1", displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        suspend fun closing(did: String, via: String, at: Long) = database.deviceDao().putClosing(DeviceClosingEntity(did, "d1", via, ByteArray(64), account = false, owedAt = at))
        closing("did:given-a-time", "did:mb:open", at = 5)
        closing("did:of-a-deleted-chat", "did:mb:gone", at = HELD_BACK)
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:open", wakeKey = "k", state = "ACTIVE"))

        assertEquals(listOf(false, false), listOf(state.observeHeld().first(), state.observeWaiting().first()))

        closing("did:held", "did:mb:open", at = HELD_BACK)
        database.messageControlOutboxDao().enqueue(MessageControlOutboxEntity(ControlOutboxKind.DEVICES.name, "c1", "", "", "did:peer:their-root", 1, "{}", RemovalTelling.QUIET))
        assertEquals(listOf(true, true), listOf(state.observeHeld().first(), state.observeWaiting().first()))

        state.tellNow()
        assertEquals(false, state.observeWaiting().first())
        assertEquals(RemovalTelling.AT_ONCE, database.messageControlOutboxDao().removalOf("c1", "did:peer:their-root"))
    }
}
