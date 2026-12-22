package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.receipts.testReceiptBatcher
import com.nyx.nyxchat.domain.chat.handler.IncomingChatMessageHandler
import com.nyx.nyxchat.domain.control.MessageEditCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.repository.ControlOutcome
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * A group message that mentions us, from the frame to the chat list's mark and the notification,
 * against a real in-memory database: a mute holds against a mention, the mark goes
 * with the last unread message, and an edit that adds a mention marks without a sound.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MentionsFlowTest {

    private companion object {
        const val GROUP_ID = "group-conversation-1"
        const val DIRECT_ID = "direct-conversation-1"
        const val OUR_GROUP_DID = "did:key:zOurGroup0000000000000"
        const val OUR_DID = "did:key:zOurPairwise000000000"
        const val PEER_DID = "did:key:zPeerPairwise00000000"
        const val ALICE_G = "did:key:zAliceGroup000000000"
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val MENTION_OF_US = "hi @Me"
        const val ID_1 = "11111111-1111-4111-8111-111111111111"
        const val ID_2 = "22222222-2222-4222-8222-222222222222"
        const val ID_3 = "33333333-3333-4333-8333-333333333333"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var messages: MessageRepositoryImpl
    private lateinit var handler: IncomingChatMessageHandler
    private lateinit var control: MessageControlRepositoryImpl

    private val groupRepository: GroupRepository = mock()
    private val incomingNotifier: IncomingNotifier = mock()
    private val webSocketRepository: WebSocketRepository = mock()

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        messages = MessageRepositoryImpl(
            messageDao = database.messageDao(),
            conversationDao = database.conversationDao(),
            groupMemberDao = database.groupMemberDao(),
            groupInviteDao = mock(),
            groupRosterOutboxDao = mock(),
            contactDao = database.contactDao(),
            naviaManager = mock<NaviaManager>(),
            webSocketRepository = webSocketRepository,
            groupRepository = groupRepository,
            transaction = InlineTransactionRunner,
            mediatorAuthAdvertiser = mock(),
            chatDeleteOutboxDao = mock(),
            outgoingAttachments = com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments,
            whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
        )
        control = MessageControlRepositoryImpl(database.messageDao(), database.conversationDao(), database.contactDao(), database.groupMemberDao(), database.avatarDao(), InlineTransactionRunner) { System.currentTimeMillis() }
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(groupRepository.findGroupIdByMemberDid(ALICE_G)).thenReturn(GROUP_ID)
        handler = IncomingChatMessageHandler(messages, groupRepository, incomingNotifier, testReceiptBatcher(messages), mock())
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP_ID, groupDid = OUR_GROUP_DID, displayName = "Me", isSelf = true, addedAt = 0L))
        database.groupMemberDao().insertMember(GroupMemberEntity(groupId = GROUP_ID, groupDid = ALICE_G, displayName = "Alice", addedAt = 0L))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun givenGroup(mutedUntil: Long? = null, hidden: Boolean = false) {
        database.conversationDao().insertConversation(
            ConversationEntity(id = GROUP_ID, displayName = "Group", participants = "[]", mutedUntil = mutedUntil, isHidden = hidden, timestamp = 0L, type = ConversationType.GROUP.name),
        )
    }

    private fun frame(id: String, body: String) = JSONObject().put("id", id).put("type", TYPE_CHAT).put("from", ALICE_G).put("body", body).toString()

    private fun mentioning(did: String, text: String = MENTION_OF_US, start: Int = 3, len: Int = 3) = """{"text":"$text","mentions":[{"start":$start,"len":$len,"did":"$did"}]}"""

    private suspend fun conversation() = database.conversationDao().getConversationById(GROUP_ID)!!

    private fun readEverything() = database.openHelper.writableDatabase.execSQL("UPDATE messages SET status = 'READ'")

    @Test
    fun `a mention in a muted group posts no notification but still marks the chat`() = runTest {
        givenGroup(mutedUntil = Long.MAX_VALUE)

        handler.handleMessage(frame(ID_1, mentioning(OUR_GROUP_DID)))
        handler.handleMessage(frame(ID_2, mentioning(OUR_GROUP_DID)))

        verify(incomingNotifier, never()).notifyChatIncoming(any())
        assertTrue(conversation().unreadMention)
        assertEquals(2, conversation().unreadCount)
    }

    @Test
    fun `a muted group stays silent without a mention of us`() = runTest {
        givenGroup(mutedUntil = Long.MAX_VALUE)

        handler.handleMessage(frame(ID_1, "hi"))
        handler.handleMessage(frame(ID_2, mentioning(ALICE_G)))

        verify(incomingNotifier, never()).notifyChatIncoming(any())
        assertFalse(conversation().unreadMention)
    }

    @Test
    fun `the mark stands with the unread messages and goes when the count reaches zero`() = runTest {
        givenGroup()

        handler.handleMessage(frame(ID_1, mentioning(OUR_GROUP_DID)))
        handler.handleMessage(frame(ID_2, "later"))
        assertTrue(conversation().unreadMention)
        assertTrue(ConversationMapper.toDomainModel(conversation()).showsMentionMark)

        readEverything()
        database.conversationDao().recountUnread(GROUP_ID, OUR_GROUP_DID)

        assertFalse(conversation().unreadMention)
        assertFalse(ConversationMapper.toDomainModel(conversation()).copy(unreadCount = 0, unreadMention = true).showsMentionMark)
    }

    @Test
    fun `a mention of another member does not mark the chat`() = runTest {
        givenGroup()

        handler.handleMessage(frame(ID_1, mentioning(ALICE_G)))

        assertFalse(conversation().unreadMention)
        assertEquals(listOf(ALICE_G), messagesOf().single().mentions.map { it.did })
    }

    @Test
    fun `a direct thread reads the text and ignores the array`() = runTest {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = DIRECT_ID,
                    name = "Chat",
                    participants = listOf(
                        Participant(OUR_DID, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                        Participant(PEER_DID, "Peer", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
                    ),
                    lastMessage = null,
                    unreadCount = 0,
                    isPinned = false,
                    createdAt = 0L,
                    updatedAt = 0L,
                    type = ConversationType.DIRECT,
                    status = ConversationStatus.ACTIVE,
                    avatarUrl = null,
                ),
            ),
        )

        handler.handleMessage(JSONObject().put("id", ID_1).put("type", TYPE_CHAT).put("from", PEER_DID).put("body", mentioning(OUR_GROUP_DID)).toString())

        val row = database.messageDao().findBySenderAndWireId(PEER_DID, ID_1)!!
        assertEquals(MENTION_OF_US, row.content)
        assertNull(row.mentions)
    }

    @Test
    fun `an edit that adds a mention of us marks an unread message without a sound`() = runTest {
        givenGroup()
        handler.handleMessage(frame(ID_1, "hi there"))
        verify(incomingNotifier, times(1)).notifyChatIncoming(any())

        val outcome = applyEdit(ID_1, mentioning(OUR_GROUP_DID))

        assertEquals(ControlOutcome.APPLIED, outcome)
        assertTrue(conversation().unreadMention)
        assertEquals(1, messagesOf().single().mentions.size)
        verify(incomingNotifier, times(1)).notifyChatIncoming(any())
    }

    @Test
    fun `an edit that adds a mention to a message already read marks nothing`() = runTest {
        givenGroup()
        handler.handleMessage(frame(ID_1, "hi there"))
        readEverything()
        database.conversationDao().recountUnread(GROUP_ID, OUR_GROUP_DID)

        applyEdit(ID_1, mentioning(OUR_GROUP_DID))

        assertFalse(conversation().unreadMention)
    }

    @Test
    fun `an edit that takes the mention out clears the row and leaves the mark until read`() = runTest {
        givenGroup()
        handler.handleMessage(frame(ID_1, mentioning(OUR_GROUP_DID)))

        applyEdit(ID_1, """{"text":"never mind"}""")

        assertTrue(messagesOf().single().mentions.isEmpty())
        assertTrue(conversation().unreadMention)
    }

    private suspend fun messagesOf() = database.messageDao().getMessagesForConversation(GROUP_ID).first().map { com.nyx.nyxchat.data.local.database.mapper.MessageMapper.toDomainModel(it) }

    private suspend fun applyEdit(wireId: String, body: String, at: Long = 5L): ControlOutcome {
        val text = JSONObject(body)
        val edit = JSONObject().put("id", wireId).put("at", at).put("text", text.getString("text"))
        text.optJSONArray("mentions")?.let { edit.put("mentions", it) }
        return control.applyEdit(GROUP_ID, ALICE_G, MessageEditCodec.parse(edit)!!, edit.toString())
    }
}
