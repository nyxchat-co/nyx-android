package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.MOVED_ROOT_SCOPE
import com.nyx.nyxchat.data.local.database.dao.NEW_CHAT_SCOPE
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomChatSetupsTest {

    private val direct = Executor { it.run() }
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(direct)
        .setTransactionExecutor(direct)
        .build()
    private val level = MutableStateFlow(PrivacyLevel.MAXIMUM)
    private val routes: MediatorRouteRepository = mock { on { privacyLevel } doReturn level }
    private val setups = RoomChatSetups(
        database.deviceDao(),
        OwnRoots(database.conversationDao(), database.groupMemberDao()),
        DeviceDirectory(database.deviceDao()),
        routes,
        database.conversationDao(),
    )

    @After
    fun tearDown() = database.close()

    private suspend fun chat(id: String) {
        val me = Participant("did:peer:our-$id", "me", null, ParticipantRole.MEMBER, 1, true)
        val them = Participant("did:peer:their-$id", "them", null, ParticipantRole.MEMBER, 1, false)
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation(id, id, listOf(me, them), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)),
        )
    }

    private suspend fun of(id: String) = setups.observe(id).first()

    @Test
    fun `a linked device at Maximum cannot write in a chat until the chat has a DID of this device`() = runTest {
        chat("old")
        chat("new")
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}new", 1))
        assertEquals("the main device", null, of("old"))
        assertEquals("the main device", emptySet<String>(), setups.observeNotReady().first())

        database.deviceDao().putOwnDevice(OwnDeviceEntity("phone", "Phone", "android", main = true, linkOurDid = "did:peer:a", linkPeerDid = "did:peer:b"))
        assertEquals(ChatSetup.NOT_SET_UP, of("old"))
        assertEquals(ChatSetup.BEING_SET_UP, of("new"))
        assertEquals("a chat that is not there", null, of("none"))
        assertEquals(setOf("old", "new"), setups.observeNotReady().first())

        level.value = PrivacyLevel.TOR
        assertEquals("below Maximum", null, of("old"))

        level.value = PrivacyLevel.MAXIMUM
        database.deviceDao().putDevice(DeviceEntity("did:peer:mine", "did:peer:our-new", ByteArray(32), thisDevice = true))
        assertEquals("the address was made", null, of("new"))
        assertEquals(setOf("old"), setups.observeNotReady().first())
    }

    @Test
    fun `the mark of a new chat goes with the chat`() = runTest {
        chat("kept")
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}kept", 1))
        database.deviceDao().putRev(SyncRevEntity("${NEW_CHAT_SCOPE}gone", 1))

        database.deviceDao().removeMarksOfGoneChats()

        assertEquals(1L, database.deviceDao().revOf("${NEW_CHAT_SCOPE}kept"))
        assertEquals(null, database.deviceDao().revOf("${NEW_CHAT_SCOPE}gone"))
    }

    @Test
    fun `the note of a moved root goes with the chat it leads to`() = runTest {
        chat("kept")
        val dao = database.deviceDao()
        val notes = listOf("did:a did:b", "did:b did:peer:our-kept", "did:c did:d", "did:d did:gone")
        notes.forEach { dao.putRev(SyncRevEntity("$MOVED_ROOT_SCOPE$it", 1)) }

        // One link of a chain at a time, from its end
        repeat(2) { dao.removeMovedRootsOfGoneChats() }

        assertEquals(listOf(true, true, false, false), notes.map { dao.revOf("$MOVED_ROOT_SCOPE$it") != null })
    }
}
