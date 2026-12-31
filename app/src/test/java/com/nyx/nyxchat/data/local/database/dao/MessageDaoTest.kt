package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupMemberEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MessageDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var messageDao: MessageDao
    private lateinit var conversationDao: ConversationDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            org.robolectric.RuntimeEnvironment.getApplication(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()

        messageDao = database.messageDao()
        conversationDao = database.conversationDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertMessage_insertsMessageSuccessfully() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message = createTestMessage()

        // When
        messageDao.insertMessage(message)

        // Then
        val retrievedMessage = messageDao.getMessageById(message.id)
        assertNotNull(retrievedMessage)
        assertEquals(message.id, retrievedMessage?.id)
        assertEquals(message.content, retrievedMessage?.content)
        assertEquals(message.senderId, retrievedMessage?.senderId)
    }

    @Test
    fun getMessagesForConversation_returnsMessagesInCorrectOrder() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message1 = createTestMessage(id = "msg1", timestamp = 1000L)
        val message2 = createTestMessage(id = "msg2", timestamp = 2000L)
        val message3 = createTestMessage(id = "msg3", timestamp = 1500L)

        messageDao.insertMessages(listOf(message1, message2, message3))

        // When
        val messages = messageDao.getMessagesForConversation(TEST_CONVERSATION_ID).first()

        // Then
        assertEquals(3, messages.size)
        // Should be ordered by timestamp ASC
        assertEquals("msg1", messages[0].id) // 1000L
        assertEquals("msg3", messages[1].id) // 1500L
        assertEquals("msg2", messages[2].id) // 2000L
    }

    @Test
    fun getLatestMessageForConversation_returnsNewestMessage() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message1 = createTestMessage(id = "msg1", timestamp = 1000L)
        val message2 = createTestMessage(id = "msg2", timestamp = 3000L, content = "Latest message")
        val message3 = createTestMessage(id = "msg3", timestamp = 2000L)

        messageDao.insertMessages(listOf(message1, message2, message3))

        // When
        val latestMessage = messageDao.getLatestMessageForConversation(TEST_CONVERSATION_ID)

        // Then
        assertNotNull(latestMessage)
        assertEquals("msg2", latestMessage?.id)
        assertEquals("Latest message", latestMessage?.content)
    }

    @Test
    fun updateMessageStatus_updatesStatusCorrectly() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message = createTestMessage(status = "SENDING")
        messageDao.insertMessage(message)

        // When
        messageDao.updateMessageStatus(message.id, "SENT")

        // Then
        val updatedMessage = messageDao.getMessageById(message.id)
        assertEquals("SENT", updatedMessage?.status)
    }

    @Test
    fun clampUnreadCount_countsReceivedMessagesOnly() = runTest {
        conversationDao.insertConversation(createTestConversation().copy(unreadCount = 5))
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "own", status = "SENT"),
                createTestMessage(id = "local-in", status = "DELIVERED").copy(wireId = "wire-in"),
                createTestMessage(id = "own-elsewhere", status = "SENT").copy(wireId = "wire-own", fromSync = true),
                createTestMessage(id = "own-photo-elsewhere", status = "SENT").copy(wireId = "wire-photo"),
            ),
        )

        messageDao.clampUnreadCount(TEST_CONVERSATION_ID)
        assertEquals(1, conversationDao.getConversationById(TEST_CONVERSATION_ID)?.unreadCount)

        conversationDao.insertConversation(createTestConversation().copy(id = "other", unreadCount = 5))
        messageDao.insertMessage(createTestMessage(id = "other-photo", status = "SENT").copy(conversationId = "other", wireId = "wire-other"))
        messageDao.clampUnreadCounts()
        assertEquals(0, conversationDao.getConversationById("other")?.unreadCount)
    }

    @Test
    fun markConversationAsRead_marksAllMessagesAsRead() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message1 = createTestMessage(id = "msg1", status = "DELIVERED")
        val message2 = createTestMessage(id = "msg2", status = "SENT")
        val message3 = createTestMessage(id = "msg3", status = "read") // Already read

        messageDao.insertMessages(listOf(message1, message2, message3))

        // When
        messageDao.markConversationAsRead(TEST_CONVERSATION_ID)

        // Then
        val messages = messageDao.getMessagesForConversation(TEST_CONVERSATION_ID).first()
        messages.forEach { message ->
            assertEquals("read", message.status)
        }
    }

    @Test
    fun getSearchPage_walksTheHistoryNewestFirstWithoutRepeatingOrSkipping() = runTest {
        // Given - three messages share a timestamp, so the id breaks the tie
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "a", timestamp = 1L),
                createTestMessage(id = "b", timestamp = 2L),
                createTestMessage(id = "c", timestamp = 2L),
                createTestMessage(id = "d", timestamp = 2L),
                createTestMessage(id = "e", timestamp = 3L),
            ),
        )

        // When
        val first = messageDao.getSearchPage(Long.MAX_VALUE, "", 2)
        val second = messageDao.getSearchPage(first.last().timestamp, first.last().id, 2)
        val third = messageDao.getSearchPage(second.last().timestamp, second.last().id, 2)
        val fourth = messageDao.getSearchPage(third.last().timestamp, third.last().id, 2)

        // Then
        assertEquals(listOf("e", "d"), first.map { it.id })
        assertEquals(listOf("c", "b"), second.map { it.id })
        assertEquals(listOf("a"), third.map { it.id })
        assertTrue(fourth.isEmpty())
    }

    @Test
    fun getSearchPage_neverReturnsASystemLine() = runTest {
        // Given - a timer line is a code, not text, and has no sender
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "a", timestamp = 1L),
                createTestMessage(id = "line", timestamp = 2L, senderId = "", content = """{"k":"timer","secs":3600}""", status = "READ", type = "SYSTEM"),
                createTestMessage(id = "b", timestamp = 3L),
            ),
        )

        // When
        val page = messageDao.getSearchPage(Long.MAX_VALUE, "", 10)
        val tied = messageDao.getSearchPage(3L, "z", 10)

        // Then
        assertEquals(listOf("b", "a"), page.map { it.id })
        assertEquals("the keyset predicate keeps its own parentheses", listOf("b", "a"), tied.map { it.id })
    }

    @Test
    fun getOwnMessagesSince_neverReturnsASystemLine() = runTest {
        // Given - the line has no sender, so "not the peer's" alone would take it for ours
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "ours", timestamp = 2L, senderId = "did:ours"),
                createTestMessage(id = "line", timestamp = 3L, senderId = "", content = """{"k":"timer","secs":3600}""", status = "READ", type = "SYSTEM"),
                createTestMessage(id = "theirs", timestamp = 4L, senderId = "did:peer", status = "READ"),
            ),
        )

        // When
        val rows = messageDao.getOwnMessagesSince(TEST_CONVERSATION_ID, "did:peer", listOf("SENT", "DELIVERED", "READ"), 0L, emptyList(), 0L, 10)

        // Then
        assertEquals(listOf("ours"), rows.map { it.id })
    }

    @Test
    fun getOwnMessagesSince_boundsWhatIsNotDeliveredAndWhatIsApart() = runTest {
        // Given - one of each, a message composed before the peer's cut-off among them
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "sent-old", timestamp = 100L, senderId = "did:ours", status = "SENT"),
                createTestMessage(id = "sent-ancient", timestamp = 5L, senderId = "did:ours", status = "SENT"),
                createTestMessage(id = "delivered-old", timestamp = 150L, senderId = "did:ours", status = "DELIVERED"),
                createTestMessage(id = "delivered-new", timestamp = 250L, senderId = "did:ours", status = "DELIVERED"),
                createTestMessage(id = "read-new", timestamp = 300L, senderId = "did:ours", status = "READ"),
                createTestMessage(id = "sent-new", timestamp = 350L, senderId = "did:ours", status = "SENT"),
            ),
        )

        // When the window starts at 50 and the peer holds up to 200
        val rows = messageDao.getOwnMessagesSince(TEST_CONVERSATION_ID, "did:peer", listOf("SENT"), 50L, listOf("DELIVERED", "READ"), 200L, 10)

        // Then a message not delivered is owed from the window's edge, one delivered only past what the peer holds
        assertEquals(listOf("sent-old", "delivered-new", "read-new", "sent-new"), rows.map { it.id })
    }

    @Test
    fun getOwnMessagesSince_leavesOutWhatOurOtherDeviceSent() = runTest {
        // Given - a message of ours that a `sync sent` item filed here, beside one this device wrote
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "written-here", timestamp = 100L, senderId = "did:ours", status = "SENT"),
                createTestMessage(id = "from-other-device", timestamp = 200L, senderId = "did:ours", status = "SENT"),
            ),
        )
        messageDao.markFromSync("did:ours", "from-other-device")

        // When
        val rows = messageDao.getOwnMessagesSince(TEST_CONVERSATION_ID, "did:peer", listOf("SENT"), 0L, emptyList(), 0L, 10)

        // Then - the other device holds the session and resends it
        assertEquals(listOf("written-here"), rows.map { it.id })
    }

    @Test
    fun getFailedMessages_returnsOnlyFailedMessages() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val sentMessage = createTestMessage(id = "sent", status = "SENT")
        val failedMessage1 = createTestMessage(id = "failed1", status = "FAILED")
        val failedMessage2 = createTestMessage(id = "failed2", status = "FAILED")

        messageDao.insertMessages(listOf(sentMessage, failedMessage1, failedMessage2))

        // When
        val failedMessages = messageDao.getFailedMessages()

        // Then
        assertEquals(2, failedMessages.size)
        assertTrue(failedMessages.all { it.status == "FAILED" })
    }

    @Test
    fun getFailedMessages_leavesOutClosedConversations() = runTest {
        // Given a failed message in an open chat and one in a group we left (CLOSED)
        conversationDao.insertConversation(createTestConversation())
        conversationDao.insertConversation(createTestConversation(id = "group_left").copy(type = "GROUP", status = "CLOSED"))
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "failed_open", status = "FAILED"),
                createTestMessage(id = "failed_left", conversationId = "group_left", status = "FAILED"),
            ),
        )

        // When
        val failedMessages = messageDao.getFailedMessages()

        // Then the outbox never sees the closed one, which stays FAILED
        assertEquals(listOf("failed_open"), failedMessages.map { it.id })
        assertEquals("FAILED", messageDao.getMessageById("failed_left")?.status)
    }

    @Test
    fun getFailedMessages_leavesOutGroupMessagesOlderThanOurMembership() = runTest {
        // Given a group we joined again at 5_000, with a message that failed before we left it
        // and one that failed after we came back
        conversationDao.insertConversation(createTestConversation(id = "group_rejoined").copy(type = "GROUP", status = "ACTIVE"))
        database.groupMemberDao().insertMember(
            GroupMemberEntity(
                groupId = "group_rejoined",
                groupDid = "did:key:zOurNewGroupDid",
                displayName = "Alice",
                isSelf = true,
                addedAt = 5_000L,
                addedByDid = null,
            ),
        )
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "failed_before_leave", conversationId = "group_rejoined", timestamp = 4_000L, status = "FAILED"),
                createTestMessage(id = "failed_after_rejoin", conversationId = "group_rejoined", timestamp = 6_000L, status = "FAILED"),
            ),
        )

        // When
        val failedMessages = messageDao.getFailedMessages()

        // Then only the one written for the group as it is now is replayed
        assertEquals(listOf("failed_after_rejoin"), failedMessages.map { it.id })
        assertEquals("FAILED", messageDao.getMessageById("failed_before_leave")?.status)
    }

    @Test
    fun reassignSender_movesOnlyTheNamedSendersOfThatConversation() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation())
        conversationDao.insertConversation(createTestConversation(id = "other"))
        messageDao.insertMessages(
            listOf(
                createTestMessage(id = "ours_old", senderId = "did:old"),
                createTestMessage(id = "theirs", senderId = "did:bob"),
                createTestMessage(id = "elsewhere", conversationId = "other", senderId = "did:old"),
            ),
        )

        // When
        val moved = messageDao.reassignSender(TEST_CONVERSATION_ID, listOf("did:old"), "did:new")

        // Then
        assertEquals(1, moved)
        assertEquals("did:new", messageDao.getMessageById("ours_old")?.senderId)
        assertEquals("did:bob", messageDao.getMessageById("theirs")?.senderId)
        assertEquals("did:old", messageDao.getMessageById("elsewhere")?.senderId)
    }

    @Test
    fun reassignSender_leavesTheDidTheMessageTravelledUnderForPeersToName() = runTest {
        // Given a message of ours sent from the group DID we later left
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(id = "ours_old", senderId = "did:old"))

        // When our messages are filed under the DID of the group we joined again
        messageDao.reassignSender(TEST_CONVERSATION_ID, listOf("did:old"), "did:new")

        // Then a peer's reference (old DID, id) still finds it and (new DID, id) does not, and
        // the same pair resolves a quote to its local id
        assertEquals("did:new", messageDao.getMessageById("ours_old")?.senderId)
        assertEquals("did:old", messageDao.getMessageById("ours_old")?.wireSenderId)
        assertEquals("ours_old", messageDao.findBySenderAndWireId("did:old", "ours_old")?.id)
        assertEquals(null, messageDao.findBySenderAndWireId("did:new", "ours_old"))
        assertEquals(
            listOf(Triple("ours_old", "did:old", "ours_old")),
            messageDao.resolveWireIds(TEST_CONVERSATION_ID, listOf("ours_old")).map { Triple(it.id, it.senderId, it.wireId) },
        )
    }

    @Test
    fun aMessageOfTheNewDidMayReuseTheWireIdOfARefiledOne() = runTest {
        // Given our message refiled from the old DID to the new one
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(id = "ours_old", senderId = "did:old"))
        messageDao.reassignSender(TEST_CONVERSATION_ID, listOf("did:old"), "did:new")

        // When a row travelling under the new DID carries the same wire id
        messageDao.insertNewMessage(createTestMessage(id = "ours_new", senderId = "did:new").copy(wireId = "ours_old"))

        // Then both stand, each found by the DID it travelled under
        assertEquals("ours_old", messageDao.findBySenderAndWireId("did:old", "ours_old")?.id)
        assertEquals("ours_new", messageDao.findBySenderAndWireId("did:new", "ours_old")?.id)
    }

    @Test
    fun deleteMessagesForConversation_removesAllMessages() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        val message1 = createTestMessage(id = "msg1")
        val message2 = createTestMessage(id = "msg2")

        messageDao.insertMessages(listOf(message1, message2))

        // Verify messages exist
        assertEquals(2, messageDao.getMessagesForConversation(TEST_CONVERSATION_ID).first().size)

        // When
        messageDao.deleteMessagesForConversation(TEST_CONVERSATION_ID)

        // Then
        val messages = messageDao.getMessagesForConversation(TEST_CONVERSATION_ID).first()
        assertTrue(messages.isEmpty())
    }

    // Helper methods and constants
    companion object {
        private const val TEST_CONVERSATION_ID = "conv_test"
        private const val TEST_SENDER_ID = "sender_test"
        private const val TEST_CURRENT_USER_ID = "current_user_test"
    }

    // transitionStatus (compare-and-set)

    @Test
    fun transitionStatus_movesARowInTheExpectedStatusAndReportsOneRow() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(status = "SENDING"))

        // When
        val moved = messageDao.transitionStatus("msg_test", listOf("SENDING"), "SENT")

        // Then
        assertEquals(1, moved)
        assertEquals("SENT", messageDao.getMessageById("msg_test")?.status)
    }

    @Test
    fun transitionStatus_leavesADeliveredRowAloneWhenSendingIsExpected() = runTest {
        // Given a receipt already moved the row while the send path was still working
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(status = "DELIVERED"))

        // When the send path settles from SENDING
        val movedToSent = messageDao.transitionStatus("msg_test", listOf("SENDING"), "SENT")
        val movedToFailed = messageDao.transitionStatus("msg_test", listOf("SENDING"), "FAILED")

        // Then nothing moves and the receipt's DELIVERED stands
        assertEquals(0, movedToSent)
        assertEquals(0, movedToFailed)
        assertEquals("DELIVERED", messageDao.getMessageById("msg_test")?.status)
    }

    @Test
    fun transitionStatus_acceptsAnyStatusInTheFromList() = runTest {
        // Given one row in each status a receipt might meet
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(id = "sending", status = "SENDING"))
        messageDao.insertMessage(createTestMessage(id = "sent", status = "SENT"))
        messageDao.insertMessage(createTestMessage(id = "failed", status = "FAILED"))
        val sendingOrSent = listOf("SENDING", "SENT")

        // When
        val fromSending = messageDao.transitionStatus("sending", sendingOrSent, "DELIVERED")
        val fromSent = messageDao.transitionStatus("sent", sendingOrSent, "DELIVERED")
        val fromFailed = messageDao.transitionStatus("failed", sendingOrSent, "DELIVERED")

        // Then SENDING and SENT move; FAILED is not in the list, so it stays
        assertEquals(1, fromSending)
        assertEquals(1, fromSent)
        assertEquals(0, fromFailed)
        assertEquals("DELIVERED", messageDao.getMessageById("sending")?.status)
        assertEquals("DELIVERED", messageDao.getMessageById("sent")?.status)
        assertEquals("FAILED", messageDao.getMessageById("failed")?.status)
    }

    @Test
    fun transitionStatus_movesAFailedRowWhenFailedIsInTheFromList() = runTest {
        // Given the from-set a receipt uses in a direct or whistle conversation, and one row in
        // each status that receipt might meet
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertMessage(createTestMessage(id = "failed", status = "FAILED"))
        messageDao.insertMessage(createTestMessage(id = "delivered", status = "DELIVERED"))
        messageDao.insertMessage(createTestMessage(id = "read", status = "READ"))
        val sendingSentOrFailed = listOf("SENDING", "SENT", "FAILED")

        // When
        val fromFailed = messageDao.transitionStatus("failed", sendingSentOrFailed, "DELIVERED")
        val fromDelivered = messageDao.transitionStatus("delivered", sendingSentOrFailed, "DELIVERED")
        val fromRead = messageDao.transitionStatus("read", sendingSentOrFailed, "DELIVERED")

        // Then FAILED moves and leaves the outbox; READ is past the target and stays
        assertEquals(1, fromFailed)
        assertEquals(0, fromDelivered)
        assertEquals(0, fromRead)
        assertEquals("DELIVERED", messageDao.getMessageById("failed")?.status)
        assertEquals("READ", messageDao.getMessageById("read")?.status)
        assertTrue(messageDao.getFailedMessages().isEmpty())
    }

    @Test
    fun transitionStatus_reportsNothingForAMissingRow() = runTest {
        // When
        val moved = messageDao.transitionStatus("no-such-message", listOf("SENDING", "SENT"), "DELIVERED")

        // Then
        assertEquals(0, moved)
    }

    @Test
    fun moveMessagesToConversation_refilesOnlyTheSourceConversationsMessages() = runTest {
        // Given a leftover conversation holding two messages, and the live one with its own
        conversationDao.insertConversation(createTestConversation(id = "leftover"))
        conversationDao.insertConversation(createTestConversation(id = "live"))
        conversationDao.insertConversation(createTestConversation(id = "unrelated"))
        messageDao.insertMessage(createTestMessage(id = "early-1", conversationId = "leftover"))
        messageDao.insertMessage(createTestMessage(id = "early-2", conversationId = "leftover"))
        messageDao.insertMessage(createTestMessage(id = "live-1", conversationId = "live"))
        messageDao.insertMessage(createTestMessage(id = "other-1", conversationId = "unrelated"))

        // When
        val moved = messageDao.moveMessagesToConversation("leftover", "live")

        // Then
        assertEquals(2, moved)
        assertEquals(
            setOf("early-1", "early-2", "live-1"),
            messageDao.getMessagesForConversation("live").first().map { it.id }.toSet(),
        )
        assertTrue(messageDao.getMessagesForConversation("leftover").first().isEmpty())
        assertEquals("unrelated", messageDao.getMessageById("other-1")?.conversationId)
    }

    @Test
    fun moveMessagesToConversation_keepsTheMessagesWhenTheSourceIsDeletedAfterwards() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation(id = "leftover"))
        conversationDao.insertConversation(createTestConversation(id = "live"))
        messageDao.insertMessage(createTestMessage(id = "early-1", conversationId = "leftover"))

        // When the leftover row goes after its messages moved
        messageDao.moveMessagesToConversation("leftover", "live")
        conversationDao.deleteConversationById("leftover")

        // Then the foreign key cascade finds nothing of it to take
        assertEquals("live", messageDao.getMessageById("early-1")?.conversationId)
    }

    // a message's identity is (sender_id, wire_id)

    @Test
    fun twoSendersMaySendTheSameWireId() = runTest {
        conversationDao.insertConversation(createTestConversation())

        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))
        messageDao.insertNewMessage(createTestMessage(id = "local-b", senderId = "did:key:zBob").copy(wireId = "W"))

        assertEquals("local-a", messageDao.findBySenderAndWireId("did:key:zAna", "W")?.id)
        assertEquals("local-b", messageDao.findBySenderAndWireId("did:key:zBob", "W")?.id)
    }

    @Test
    fun insertNewMessage_refusesASecondRowWithTheSameSenderAndWireId() = runTest {
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))

        val failure = runCatching {
            messageDao.insertNewMessage(createTestMessage(id = "local-b", senderId = "did:key:zAna", content = "second").copy(wireId = "W"))
        }.exceptionOrNull()

        assertTrue(failure.toString(), failure is android.database.sqlite.SQLiteConstraintException)
        assertEquals(1, messageDao.getMessageCounts().single().messageCount)
        assertEquals("local-a", messageDao.findBySenderAndWireId("did:key:zAna", "W")?.id)
    }

    @Test
    fun insertNewMessage_refusesARowWhoseLocalIdIsTaken() = runTest {
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))

        val failure = runCatching {
            messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zBob").copy(wireId = "W"))
        }.exceptionOrNull()

        assertTrue(failure.toString(), failure is android.database.sqlite.SQLiteConstraintException)
        assertEquals("did:key:zAna", messageDao.getMessageById("local-a")?.senderId)
    }

    @Test
    fun anUpsertOfAnotherLocalIdUnderTheSameSenderAndWireId_isNotAWayToStoreAnInboundMessage() = runTest {
        // Records what @Upsert does with the pair, so no inbound path is routed through it: the
        // insert collides on the unique index, the upsert falls back to an update by primary key,
        // and no row has this local id
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))

        val failure = runCatching { messageDao.insertMessage(createTestMessage(id = "local-b", senderId = "did:key:zAna", content = "second").copy(wireId = "W")) }.exceptionOrNull()

        assertEquals(null, failure)
        assertEquals(null, messageDao.getMessageById("local-b"))
        assertEquals("Test message content", messageDao.findBySenderAndWireId("did:key:zAna", "W")?.content)
        assertEquals(1, messageDao.getMessageCounts().single().messageCount)
    }

    @Test
    fun findBySenderAndWireId_returnsOnlyTheNamedSendersRow() = runTest {
        conversationDao.insertConversation(createTestConversation())
        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))

        assertEquals(null, messageDao.findBySenderAndWireId("did:key:zBob", "W"))
        assertEquals(null, messageDao.findBySenderAndWireId("did:key:zAna", "local-a"))
        assertEquals("local-a", messageDao.findBySenderAndWireId("did:key:zAna", "W")?.id)
    }

    @Test
    fun resolveWireIds_isScopedToTheConversationAndReturnsLocalIds() = runTest {
        conversationDao.insertConversation(createTestConversation())
        conversationDao.insertConversation(createTestConversation("other"))
        messageDao.insertNewMessage(createTestMessage(id = "local-a", senderId = "did:key:zAna").copy(wireId = "W"))
        messageDao.insertNewMessage(createTestMessage(id = "local-b", senderId = "did:key:zBob").copy(wireId = "W"))
        messageDao.insertNewMessage(createTestMessage(id = "local-c", conversationId = "other", senderId = "did:key:zAna").copy(wireId = "X"))

        val rows = messageDao.resolveWireIds(TEST_CONVERSATION_ID, listOf("W", "X", "gone"))

        assertEquals(
            setOf(Triple("local-a", "did:key:zAna", "W"), Triple("local-b", "did:key:zBob", "W")),
            rows.map { Triple(it.id, it.senderId, it.wireId) }.toSet(),
        )
    }

    private fun createTestConversation(
        id: String = TEST_CONVERSATION_ID,
    ): ConversationEntity = ConversationEntity(
        id = id,
        displayName = "Test Conversation",
        participants = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000}]""",
        timestamp = System.currentTimeMillis(),
        type = "DIRECT",
    )

    private fun createTestMessage(
        id: String = "msg_test",
        conversationId: String = TEST_CONVERSATION_ID,
        senderId: String = TEST_SENDER_ID,
        content: String = "Test message content",
        timestamp: Long = System.currentTimeMillis(),
        status: String = "SENT",
        type: String = "TEXT",
    ): MessageEntity = MessageEntity(
        id = id,
        wireId = id,
        conversationId = conversationId,
        senderId = senderId,
        content = content,
        timestamp = timestamp,
        status = status,
        type = type,
    )
}
