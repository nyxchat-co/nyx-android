package com.nyx.nyxchat.data.call

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.dao.CallDao
import com.nyx.nyxchat.data.local.database.entity.CallEntity
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallLogEntry
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The call log over Room (`docs/protocols/calls.md`, "On the device"): what the tab lists, what a restart closes and what a stray row does. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class CallLogRoomTest {

    private lateinit var database: TestAppDatabase
    private lateinit var dao: CallDao
    private var now = 10_000_000L

    private val store get() = CallLogStore(dagger.Lazy { dao }, WallClock { now })

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.callDao()
        database.conversationDao().insertConversation(conversation("conv-open", hidden = false))
        database.conversationDao().insertConversation(conversation("conv-hidden", hidden = true))
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `should leave the calls of a hidden conversation out of the call log`() = runTest {
        // Given
        dao.put(call("call-open", "conv-open", createdAt = 1))
        dao.put(call("call-hidden", "conv-hidden", createdAt = 2))

        // When
        val listed = store.observeAll().first().map { it.callId }

        // Then
        assertEquals(listOf("call-open"), listed)
        assertEquals("the chat itself still shows its own calls", listOf("call-hidden"), store.observeFor("conv-hidden").first().map { it.callId })
    }

    @Test
    fun `should open the row again for a call that was filed and then answered`() = runTest {
        // Given a declined call
        val id = CallIds.LOW_ID
        fun entry(outcome: CallOutcome, connected: Boolean = false) = CallLogEntry(id, "conv-open", CallDirection.INCOMING, CallMedia.AUDIO, outcome, connected)
        store.write(entry(CallOutcome.DECLINED))

        // When it is answered after all, and lasts
        now += 1_000
        store.write(entry(CallOutcome.IN_PROGRESS))
        assertNull(dao.get(id.value)?.endedAt)
        now += 1_000
        store.write(entry(CallOutcome.IN_PROGRESS, connected = true))
        now += 60_000
        store.write(entry(CallOutcome.ANSWERED, connected = true))

        // Then it ends where it ended last
        val row = checkNotNull(dao.get(id.value))
        assertEquals(60_000, checkNotNull(row.endedAt) - checkNotNull(row.connectedAt))
    }

    @Test
    fun `should fail every call in progress after a restart and return only the young ones we placed or that had connected`() = runTest {
        // Given
        dao.put(call("young", "conv-open", createdAt = now - 60_000, outcome = "IN_PROGRESS").copy(direction = "OUTGOING"))
        dao.put(call("rang only", "conv-open", createdAt = now - 60_000, outcome = "IN_PROGRESS"))
        dao.put(call("old", "conv-open", createdAt = now - CallConstants.INTERRUPTED_END_WINDOW_MS - 1, outcome = "IN_PROGRESS").copy(direction = "OUTGOING"))
        dao.put(call("done", "conv-open", createdAt = now - 1_000, outcome = "ANSWERED"))
        dao.put(call("talking", "conv-open", createdAt = now - 90_000, outcome = "IN_PROGRESS", connectedAt = now - 80_000))

        // When
        val owed = store.failInterrupted()

        // Then
        assertEquals(listOf("young", "talking"), owed.map { it.callId }.sortedByDescending { it == "young" })
        assertEquals("a call that was answered stays answered", "ANSWERED", dao.get("talking")?.outcome)
        assertEquals(emptyList<CallEntity>(), dao.inProgress())
        assertEquals("FAILED", dao.get("old")?.outcome)
        assertEquals("ANSWERED", dao.get("done")?.outcome)
    }

    @Test
    fun `should skip a row with a value it does not know instead of failing the list`() = runTest {
        // Given
        dao.put(call("known", "conv-open", createdAt = 1))
        dao.put(call("newer", "conv-open", createdAt = 2, outcome = "SOMETHING_NEW"))
        dao.put(call("odd-media", "conv-open", createdAt = 3, media = "HOLOGRAM"))
        val repository = CallLogRepositoryImpl(store, dagger.Lazy { database.conversationDao() }, dagger.Lazy { ChatSetups { flowOf(null) } })

        // When
        val rows = repository.observeAll().first()

        // Then
        assertEquals(listOf("known"), rows.map { it.callId })
    }

    @Test
    fun `should offer no call in a chat this device cannot write in yet`() = runTest {
        // Given a contact who can be called
        val me = Participant("did:peer:us", "me", null, ParticipantRole.MEMBER, 1, true)
        val them = Participant("did:peer:them", "Ana", null, ParticipantRole.MEMBER, 1, false)
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(Conversation("conv-ready", "Ana", listOf(me, them), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)),
        )
        dao.put(call("ana", "conv-ready", createdAt = 1))

        // When the chat is ready, and when it is not
        val offered = listOf(emptySet(), setOf("conv-ready")).map { notReady ->
            val setups = object : ChatSetups {
                override fun observe(conversationId: String) = flowOf(null)
                override fun observeNotReady() = flowOf(notReady)
            }
            CallLogRepositoryImpl(store, dagger.Lazy { database.conversationDao() }, dagger.Lazy { setups }).observeAll().first().single().canCall
        }

        // Then
        assertEquals(listOf(true, false), offered)
    }

    @Test
    fun `should delete the calls of one contact and leave the others`() = runTest {
        // Given
        dao.put(call("ana-1", "conv-open", createdAt = 1))
        dao.put(call("ana-2", "conv-open", createdAt = 2))
        dao.put(call("hidden-1", "conv-hidden", createdAt = 3))

        // When
        store.dropForConversation("conv-open")

        // Then
        assertEquals(emptyList<String>(), store.observeFor("conv-open").first().map { it.callId })
        assertEquals(listOf("hidden-1"), store.observeFor("conv-hidden").first().map { it.callId })
    }

    @Test
    fun `should delete only the calls asked for by id`() = runTest {
        // Given
        dao.put(call("a", "conv-open", createdAt = 1))
        dao.put(call("b", "conv-open", createdAt = 2))
        dao.put(call("c", "conv-open", createdAt = 3))

        // When
        store.drop(listOf("a", "c"))

        // Then
        assertEquals(listOf("b"), store.observeFor("conv-open").first().map { it.callId })
    }

    @Test
    fun `should clear the visible log and keep the calls of a hidden conversation`() = runTest {
        // Given
        dao.put(call("open", "conv-open", createdAt = 1))
        dao.put(call("hidden", "conv-hidden", createdAt = 2))

        // When
        store.dropAll()

        // Then
        assertEquals(emptyList<String>(), store.observeAll().first().map { it.callId })
        assertEquals(listOf("hidden"), store.observeFor("conv-hidden").first().map { it.callId })
    }

    private fun conversation(id: String, hidden: Boolean) = ConversationEntity(
        id = id,
        displayName = "Ana",
        participants = "[]",
        timestamp = 1_000,
        type = "DIRECT",
        isHidden = hidden,
    )

    private fun call(id: String, conversationId: String, createdAt: Long, outcome: String = "MISSED", media: String = "AUDIO", connectedAt: Long? = null) = CallEntity(
        callId = id,
        conversationId = conversationId,
        direction = "INCOMING",
        media = media,
        outcome = outcome,
        createdAt = createdAt,
        connectedAt = connectedAt,
    )
}
