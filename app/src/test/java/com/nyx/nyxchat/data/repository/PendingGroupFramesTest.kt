package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.domain.attachment.handler.IncomingAttachmentMessageHandler
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.StaleListHandler
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The buffer for a group member's frames that arrive before the roster naming them. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PendingGroupFramesTest {

    private companion object {
        const val GROUP_ID = "group-1"
        const val OUR_DID = "did:key:zOurGroupDid"
        const val BOB_DID = "did:key:zBobGroupDid"
        const val EVE_DID = "did:key:zEveGroupDid"
        const val NOW = 10_000_000_000L
        const val CHAT = DidCommTypes.CHAT_MESSAGE
        const val ATTACH = DidCommTypes.ATTACHMENT
    }

    private lateinit var database: TestAppDatabase
    private val messageRepository: MessageRepository = mock()
    private val chat: IncomingChatMessageHandler = mock()
    private val attachment: IncomingAttachmentMessageHandler = mock()
    private val staleList: StaleListHandler = mock()
    private var now = NOW
    private lateinit var pending: PendingGroupFrames

    @Before
    fun setup() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.conversationDao().insertConversation(ConversationEntity(id = GROUP_ID, displayName = "G", participants = "[]", timestamp = 1L, type = "GROUP"))
        database.groupMemberDao().insertMember(member(OUR_DID, isSelf = true))
        whenever(messageRepository.getConversationById(GROUP_ID)).thenReturn(mock<Conversation>())
        pending = PendingGroupFrames(database.groupPendingFrameDao(), database.groupMemberDao(), messageRepository, { chat }, { attachment }, { mock() }, { staleList }, { mock() }) { now }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a frame addressed to one of our group DIDs is held and replayed in order once its sender is a member`() = runTest {
        val first = frame("id-1", BOB_DID, CHAT)
        val second = frame("id-2", BOB_DID, ATTACH)
        pending.hold(first, BOB_DID, "id-1")
        pending.hold(second, BOB_DID, "id-2")

        pending.release(GROUP_ID)
        verify(chat, never()).handleMessage(any())

        database.groupMemberDao().insertMember(member(BOB_DID))
        pending.release(GROUP_ID)

        inOrder(chat, attachment) {
            verify(chat).handleMessage(first.toString())
            verify(attachment).handleMessage(second.toString())
        }
        pending.release(GROUP_ID)
        verify(chat, org.mockito.kotlin.times(1)).handleMessage(any())
    }

    @Test
    fun `a frame not addressed to a group of ours is not held`() = runTest {
        val stranger = frame("id-1", BOB_DID, CHAT, to = "did:peer:2.Ez")

        pending.hold(stranger, BOB_DID, "id-1")
        assertEquals(0, database.groupPendingFrameDao().getReleasable(GROUP_ID).size)
    }

    @Test
    fun `a redelivered frame is held once`() = runTest {
        pending.hold(frame("id-1", BOB_DID, CHAT), BOB_DID, "id-1")
        pending.hold(frame("id-1", BOB_DID, CHAT), BOB_DID, "id-1")
        database.groupMemberDao().insertMember(member(BOB_DID))

        pending.release(GROUP_ID)

        verify(chat, org.mockito.kotlin.times(1)).handleMessage(any())
    }

    @Test
    fun `a frame older than the age limit is dropped`() = runTest {
        pending.hold(frame("id-1", BOB_DID, CHAT), BOB_DID, "id-1")
        database.groupMemberDao().insertMember(member(BOB_DID))

        now += AppConstants.Group.PENDING_FRAME_MAX_AGE_MS + 1
        pending.release(GROUP_ID)

        verify(chat, never()).handleMessage(any())
    }

    @Test
    fun `one sender keeps its newest frames and cannot push out another sender's`() = runTest {
        pending.hold(frame("bob-1", BOB_DID, CHAT), BOB_DID, "bob-1")
        repeat(AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER + 10) {
            pending.hold(frame("eve-$it", EVE_DID, CHAT), EVE_DID, "eve-$it")
        }
        database.groupMemberDao().insertMember(member(BOB_DID))
        database.groupMemberDao().insertMember(member(EVE_DID))

        pending.release(GROUP_ID)

        verify(chat, org.mockito.kotlin.times(1 + AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER)).handleMessage(any())
        verify(chat).handleMessage(frame("bob-1", BOB_DID, CHAT).toString())
    }

    @Test
    fun `the group is capped, and its frames go with the conversation`() = runTest {
        repeat(AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP / AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER + 2) { sender ->
            repeat(AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER) { n ->
                val did = "did:key:zSender$sender"
                pending.hold(frame("s$sender-$n", did, CHAT), did, "s$sender-$n")
            }
        }
        assertEquals(AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP, countRows())

        database.conversationDao().deleteConversationById(GROUP_ID)

        assertEquals(0, countRows())
    }

    @Test
    fun `a frame over the size cap of its type is refused, one under it is kept`() = runTest {
        val cases = listOf(
            CHAT to AppConstants.Group.MAX_PENDING_CHAT_FRAME_BYTES,
            ATTACH to AppConstants.Group.MAX_PENDING_ATTACHMENT_FRAME_BYTES,
        )
        for ((type, cap) in cases) {
            assertFalse(pending.hold(frame("over-$type", BOB_DID, type, padding = cap), BOB_DID, "over-$type"))
            assertEquals(0, countRows())
            assertTrue(pending.hold(frame("under-$type", BOB_DID, type, padding = cap - 1_000), BOB_DID, "under-$type"))
            assertEquals(1, countRows())
            database.groupPendingFrameDao().clearGroup(GROUP_ID)
        }
    }

    @Test
    fun `the bytes of a group are capped`() = runTest {
        val size = AppConstants.Group.MAX_PENDING_CHAT_FRAME_BYTES - 1_000
        repeat(AppConstants.Group.MAX_PENDING_BYTES_PER_GROUP / size + 8) { n ->
            val did = "did:key:zSender${n % 4}"
            pending.hold(frame("b$n", did, CHAT, padding = size), did, "b$n")
        }

        assertTrue(totalBytes() <= AppConstants.Group.MAX_PENDING_BYTES_PER_GROUP)
        assertTrue(countRows() > 0)
    }

    @Test
    fun `a flood of strangers trims their own frames before a member's`() = runTest {
        pending.hold(frame("bob-1", BOB_DID, CHAT), BOB_DID, "bob-1")
        repeat(AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP / AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER) { sender ->
            repeat(AppConstants.Group.MAX_PENDING_FRAMES_PER_SENDER) { n ->
                val did = "did:key:zStranger$sender"
                pending.hold(frame("s$sender-$n", did, CHAT), did, "s$sender-$n")
            }
        }
        database.groupMemberDao().insertMember(member(BOB_DID))

        pending.release(GROUP_ID)

        assertEquals(AppConstants.Group.MAX_PENDING_FRAMES_PER_GROUP, countRows() + 1)
        verify(chat).handleMessage(frame("bob-1", BOB_DID, CHAT).toString())
    }

    @Test
    fun `a handler that throws keeps its frame, the others still run, and the release throws at the end`() = runTest {
        val bad = frame("id-1", BOB_DID, CHAT)
        val good = frame("id-2", BOB_DID, ATTACH)
        pending.hold(bad, BOB_DID, "id-1")
        pending.hold(good, BOB_DID, "id-2")
        database.groupMemberDao().insertMember(member(BOB_DID))
        whenever(chat.handleMessage(bad.toString())).thenThrow(IllegalStateException("unreadable"))

        val failure = runCatching { pending.release(GROUP_ID) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        verify(attachment).handleMessage(good.toString())
        assertEquals(listOf("id-1"), database.groupPendingFrameDao().getReleasable(GROUP_ID).map { it.wireId })

        // Damage keeps its name, which sets the frame that released them aside
        val damage = ChatsDamagedException(IllegalStateException())
        doAnswer { throw damage }.whenever(chat).handleMessage(bad.toString())
        assertSame(damage, runCatching { pending.release(GROUP_ID) }.exceptionOrNull())
    }

    @Test
    fun `a released frame goes through the stale-list check, and one whose check fails stays`() = runTest {
        val kept = frame("id-1", BOB_DID, CHAT)
        pending.hold(kept, BOB_DID, "id-1")
        database.groupMemberDao().insertMember(member(BOB_DID))
        doAnswer { throw IllegalStateException("not queued") }.whenever(staleList).handleMessage(any(), any(), any())

        assertTrue(runCatching { pending.release(GROUP_ID) }.isFailure)
        assertEquals(1, countRows())

        doAnswer { }.whenever(staleList).handleMessage(any(), any(), any())
        pending.release(GROUP_ID)

        inOrder(chat, staleList) {
            verify(chat).handleMessage(kept.toString())
            verify(staleList).handleMessage(kept.toString(), false, false)
        }
        assertEquals(0, countRows())
    }

    @Test
    fun `a frame the handler holds again during the release keeps its row`() = runTest {
        val again = frame("id-1", BOB_DID, CHAT)
        pending.hold(again, BOB_DID, "id-1")
        database.groupMemberDao().insertMember(member(BOB_DID))
        whenever(chat.handleMessage(again.toString())).doSuspendableAnswer {
            assertFalse("the second hold stores nothing", pending.hold(again, BOB_DID, "id-1"))
        }

        pending.release(GROUP_ID)

        assertEquals(1, countRows())
    }

    @Test
    fun `pruneExpired drops aged frames with no hold or release`() = runTest {
        pending.hold(frame("id-1", BOB_DID, CHAT), BOB_DID, "id-1")

        now += AppConstants.Group.PENDING_FRAME_MAX_AGE_MS + 1
        pending.pruneExpired()

        assertEquals(0, countRows())
    }

    @Test
    fun `leaving the group clears what it held`() = runTest {
        pending.hold(frame("id-1", BOB_DID, CHAT), BOB_DID, "id-1")

        database.groupPendingFrameDao().clearGroup(GROUP_ID)

        assertEquals(0, countRows())
    }

    private fun countRows(): Int {
        database.query("SELECT COUNT(*) FROM group_pending_frames", null).use {
            it.moveToFirst()
            return it.getInt(0)
        }
    }

    private fun frame(id: String, from: String, type: String, to: String = OUR_DID, padding: Int = 0) = JSONObject()
        .put("id", id)
        .put("type", type)
        .put("from", from)
        .put("to", JSONArray().put(to))
        .put("body", "x".repeat(padding))

    private fun totalBytes(): Long = runBlocking { database.groupPendingFrameDao().totalBytes(GROUP_ID) }

    private fun member(did: String, isSelf: Boolean = false) = GroupMemberEntity(
        groupId = GROUP_ID,
        groupDid = did,
        displayName = "",
        isSelf = isSelf,
        addedAt = 1_000L,
    )
}
