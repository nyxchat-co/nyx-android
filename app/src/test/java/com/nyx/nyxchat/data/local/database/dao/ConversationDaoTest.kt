package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ConversationDaoTest {

    private lateinit var database: TestAppDatabase
    private lateinit var conversationDao: ConversationDao

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries()
            .build()

        conversationDao = database.conversationDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertConversation_insertsConversationSuccessfully() = runTest {
        // Given
        val conversation = createTestConversation()

        // When
        conversationDao.insertConversation(conversation)

        // Then
        val retrievedConversation = conversationDao.getConversationById(conversation.id)
        assertNotNull(retrievedConversation)
        assertEquals(conversation.id, retrievedConversation?.id)
        assertEquals(conversation.displayName, retrievedConversation?.displayName)
        assertEquals(conversation.type, retrievedConversation?.type)
    }

    @Test
    fun getAllConversations_returnsConversationsInCorrectOrder() = runTest {
        // Given
        val pinnedConversation = createTestConversation(
            id = "pinned",
            displayName = "Pinned Chat",
            isPinned = true,
            timestamp = 2000L,
        )
        val recentConversation = createTestConversation(
            id = "recent",
            displayName = "Recent Chat",
            isPinned = false,
            timestamp = 3000L,
        )
        val oldConversation = createTestConversation(
            id = "old",
            displayName = "Old Chat",
            isPinned = false,
            timestamp = 1000L,
        )

        conversationDao.insertConversations(listOf(pinnedConversation, recentConversation, oldConversation))

        // When
        val conversations = conversationDao.getVisibleConversations().first()

        // Then
        assertEquals(3, conversations.size)
        // Should be ordered by isPinned DESC, timestamp DESC
        assertEquals("pinned", conversations[0].id) // Pinned first
        assertEquals("recent", conversations[1].id) // Most recent unpinned
        assertEquals("old", conversations[2].id) // Oldest unpinned
    }

    @Test
    fun updateTimestamp_updatesTimestampCorrectly() = runTest {
        // Given
        val conversation = createTestConversation(timestamp = 1000L)
        conversationDao.insertConversation(conversation)
        val newTimestamp = 2000L

        // When
        conversationDao.updateTimestamp(conversation.id, newTimestamp, now = 10_000L)

        // Then
        val updatedConversation = conversationDao.getConversationById(conversation.id)
        assertEquals(newTimestamp, updatedConversation?.timestamp)
    }

    @Test
    fun updateTimestamp_neverMovesActivityBack() = runTest {
        // Given a conversation whose newest message is at 5000
        val conversation = createTestConversation(timestamp = 5000L)
        conversationDao.insertConversation(conversation)

        // When a message that waited in the mediator's queue arrives, stamped with an older time
        conversationDao.updateTimestamp(conversation.id, 3000L, now = 10_000L)

        // Then the chat keeps its place in the list
        assertEquals(5000L, conversationDao.getConversationById(conversation.id)?.timestamp)
    }

    @Test
    fun updateTimestamp_pullsATimeAheadOfNowBackBeforeComparing() = runTest {
        // Given a conversation stamped far ahead of now, by a clock that was ahead once
        val conversation = createTestConversation(timestamp = 90_000L)
        conversationDao.insertConversation(conversation)

        // When a message from now arrives
        conversationDao.updateTimestamp(conversation.id, 5_000L, now = 6_000L)

        // Then the stale future time is gone: the chat is back at now, not held at 90_000
        assertEquals(6_000L, conversationDao.getConversationById(conversation.id)?.timestamp)
    }

    @Test
    fun updatePinStatus_togglesPinStatusCorrectly() = runTest {
        // Given
        val conversation = createTestConversation(isPinned = false)
        conversationDao.insertConversation(conversation)

        // When
        conversationDao.updatePinStatus(conversation.id, true)

        // Then
        val updatedConversation = conversationDao.getConversationById(conversation.id)
        assertTrue(updatedConversation?.isPinned == true)
    }

    @Test
    fun updateMutedUntil_storesTheEndOfTheMuteAndNullClearsIt() = runTest {
        // Given
        val conversation = createTestConversation(mutedUntil = null)
        conversationDao.insertConversation(conversation)

        // When
        conversationDao.updateMutedUntil(conversation.id, 9_000L)
        assertEquals(9_000L, conversationDao.getConversationById(conversation.id)?.mutedUntil)
        conversationDao.updateMutedUntil(conversation.id, null)

        // Then
        assertNull(conversationDao.getConversationById(conversation.id)?.mutedUntil)
    }

    @Test
    fun getConversationsByType_filtersConversationsByType() = runTest {
        // Given
        val directConversation = createTestConversation(id = "direct", type = "DIRECT")
        val groupConversation = createTestConversation(id = "group", type = "GROUP")

        conversationDao.insertConversations(listOf(directConversation, groupConversation))

        // When
        val directConversations = conversationDao.getConversationsByType("DIRECT")

        // Then
        assertEquals(1, directConversations.size)
        assertEquals("direct", directConversations[0].id)
        assertEquals("DIRECT", directConversations[0].type)
    }

    @Test
    fun findDirectConversationCandidates_findsCorrectConversation() = runTest {
        // Given
        val participants = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000},{"userId":"target_user","displayName":"Target User","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]"""
        val directConversation = createTestConversation(
            id = "direct",
            type = "DIRECT",
            participants = participants,
        )
        val groupConversation = createTestConversation(id = "group", type = "GROUP")

        conversationDao.insertConversations(listOf(directConversation, groupConversation))

        // When
        val candidates = conversationDao.findDirectConversationCandidates("target_user")
        val found = ConversationMapper.firstWithParticipant(candidates, "target_user")

        // Then
        assertNotNull(found)
        assertEquals("direct", found?.id)
        assertEquals("DIRECT", found?.type)
    }

    @Test
    fun findDirectConversationCandidates_doesNotMatchOnPeerChosenDisplayName() = runTest {
        // Given a contact who set their display name to somebody else's DID. The SQL can only
        // pattern match the serialized participants, so this row comes back as a candidate.
        val spoofed = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000},{"userId":"mallory","displayName":"target_user","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]"""
        conversationDao.insertConversation(
            createTestConversation(id = "spoofed", type = "DIRECT", participants = spoofed),
        )

        // When
        val candidates = conversationDao.findDirectConversationCandidates("target_user")
        val found = ConversationMapper.firstWithParticipant(candidates, "target_user")

        // Then the LIKE matches but the userId check rejects it
        assertEquals(1, candidates.size)
        assertNull(found)
    }

    @Test
    fun deleteConversation_removesConversation() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        // Verify conversation exists
        assertNotNull(conversationDao.getConversationById(conversation.id))

        // When
        conversationDao.deleteConversation(conversation)

        // Then
        val deletedConversation = conversationDao.getConversationById(conversation.id)
        assertNull(deletedConversation)
    }

    // Helper methods
    @Test
    fun observeUnreadCount_sumsOnlyActiveUnmutedUnarchivedConversations() = runTest {
        // Given - one of each thing the query is supposed to skip, and a mute that has run out, which it counts
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "active_a", unreadCount = 3),
                createTestConversation(id = "active_b", unreadCount = 4),
                createTestConversation(id = "expired_mute", unreadCount = 5, mutedUntil = 1L),
                createTestConversation(id = "archived", unreadCount = 60, isArchived = true),
                createTestConversation(id = "muted", unreadCount = 100, mutedUntil = Long.MAX_VALUE),
                createTestConversation(id = "pending", unreadCount = 50, status = "PENDING"),
                createTestConversation(id = "muted_pending", unreadCount = 7, mutedUntil = Long.MAX_VALUE, status = "PENDING"),
            ),
        )

        // When
        val unread = conversationDao.observeUnreadCount().first()

        // Then - only the active rows that are not muted now and not archived count
        assertEquals(12, unread)
    }

    @Test
    fun setArchived_archivesOnlyTheGivenRowsAndUnpinsThem() = runTest {
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "a", isPinned = true),
                createTestConversation(id = "b", isPinned = true),
            ),
        )

        conversationDao.setArchived(listOf("a"), true)

        assertEquals(true, conversationDao.getConversationById("a")?.isArchived)
        assertEquals(false, conversationDao.getConversationById("a")?.isPinned)
        assertEquals(false, conversationDao.getConversationById("b")?.isArchived)
        assertEquals(true, conversationDao.getConversationById("b")?.isPinned)

        conversationDao.setArchived(listOf("a"), false)
        assertEquals(false, conversationDao.getConversationById("a")?.isArchived)
    }

    @Test
    fun observeUnreadCount_returnsZeroWhenThereAreNoConversations() = runTest {
        // When - SUM over no rows is NULL in SQLite, which COALESCE has to turn into 0
        val unread = conversationDao.observeUnreadCount().first()

        // Then
        assertEquals(0, unread)
    }

    @Test
    fun observeUnreadCount_returnsZeroWhenEveryUnreadConversationIsMuted() = runTest {
        // Given
        conversationDao.insertConversation(
            createTestConversation(id = "muted", unreadCount = 12, mutedUntil = Long.MAX_VALUE),
        )

        // When
        val unread = conversationDao.observeUnreadCount().first()

        // Then - muting a noisy chat has to actually quiet the badge
        assertEquals(0, unread)
    }

    @Test
    fun observeUnreadCount_reemitsWhenMuteStateChanges() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation(id = "chatty", unreadCount = 5))
        assertEquals(5, conversationDao.observeUnreadCount().first())

        // When
        conversationDao.updateMutedUntil("chatty", Long.MAX_VALUE)

        // Then - the badge is a live stream, not a one-shot read
        assertEquals(0, conversationDao.observeUnreadCount().first())
    }

    @Test
    fun deleteConversationById_removesConversation() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        // When
        conversationDao.deleteConversationById(conversation.id)

        // Then
        assertNull(conversationDao.getConversationById(conversation.id))
    }

    @Test
    fun deleteConversationById_isANoOpForAnUnknownId() = runTest {
        // Given
        val conversation = createTestConversation()
        conversationDao.insertConversation(conversation)

        // When
        conversationDao.deleteConversationById("not_a_real_id")

        // Then
        assertNotNull(conversationDao.getConversationById(conversation.id))
    }

    // whistle routing

    @Test
    fun findPeerConversationCandidates_matchesAnAcceptedWhistle() = runTest {
        // Given an accepted whistle whose organisation participant is the per-thread DID
        conversationDao.insertConversation(
            createTestConversation(
                id = "whistle",
                type = "WHISTLE",
                status = "ACTIVE",
                participants = participantsWith("thread_did"),
                orgId = "org_demo_news",
            ),
        )

        // When an ordinary chat message arrives from that DID
        val candidates = conversationDao.findPeerConversationCandidates("thread_did")
        val found = ConversationMapper.firstWithParticipant(candidates, "thread_did")

        // Then it routes with no special case in the messaging layer
        assertEquals("whistle", found?.id)
    }

    @Test
    fun findPeerConversationCandidates_ignoresAPendingWhistle() = runTest {
        // Given two whistles to the same organisation, both still waiting for their accept and
        // therefore both carrying the organisation's shared public opener DID
        conversationDao.insertConversations(
            listOf(
                createTestConversation(
                    id = "whistle_1",
                    type = "WHISTLE",
                    status = "PENDING",
                    participants = participantsWith("opener_did"),
                ),
                createTestConversation(
                    id = "whistle_2",
                    type = "WHISTLE",
                    status = "PENDING",
                    participants = participantsWith("opener_did"),
                ),
            ),
        )

        // When something arrives from the opener DID
        val candidates = conversationDao.findPeerConversationCandidates("opener_did")

        // Then nothing matches, rather than one of the two being picked arbitrarily. A message
        // from a thread DID before its rebind matches nothing here either - both are dropped,
        // which is correct: the handshake has not established that thread yet.
        assertTrue(candidates.isEmpty())
    }

    @Test
    fun findPeerConversationCandidates_stillMatchesADirectConversationThatIsPending() = runTest {
        // Given the pre-existing behaviour for direct conversations, which must not change
        conversationDao.insertConversation(
            createTestConversation(
                id = "direct",
                type = "DIRECT",
                status = "PENDING",
                participants = participantsWith("peer_did"),
            ),
        )

        // When
        val candidates = conversationDao.findPeerConversationCandidates("peer_did")

        // Then
        assertEquals(1, candidates.size)
    }

    @Test
    fun findWhistleConversationCandidates_reachesAPendingWhistleTheHandshakeHasToRebind() = runTest {
        // Given
        conversationDao.insertConversations(
            listOf(
                createTestConversation(
                    id = "whistle",
                    type = "WHISTLE",
                    status = "PENDING",
                    participants = participantsWith("opener_did"),
                ),
                createTestConversation(id = "direct", type = "DIRECT", participants = participantsWith("opener_did")),
            ),
        )

        // When
        val candidates = conversationDao.findWhistleConversationCandidates("opener_did")

        // Then whistles only, in any status - this is the handshake's own lookup
        assertEquals(listOf("whistle"), candidates.map { it.id })
    }

    @Test
    fun updateParticipants_rebindsTheOrganisationWithoutTouchingTheRestOfTheRow() = runTest {
        // Given a pending whistle on the organisation's opener DID
        conversationDao.insertConversation(
            createTestConversation(
                id = "whistle",
                type = "WHISTLE",
                status = "PENDING",
                participants = participantsWith("opener_did"),
                unreadCount = 2,
                orgId = "org_demo_news",
                logoUrl = "https://mediator.example.org/orgs/org_demo_news/logo.png",
            ),
        )

        // When the accept rebinds it to the per-thread DID
        conversationDao.updateParticipants("whistle", participantsWith("thread_did"))

        // Then only that column moved
        val row = conversationDao.getConversationById("whistle")
        assertTrue(row!!.participants.contains("thread_did"))
        assertFalse(row.participants.contains("opener_did"))
        assertEquals(2, row.unreadCount)
        assertEquals("org_demo_news", row.orgId)
        assertEquals("https://mediator.example.org/orgs/org_demo_news/logo.png", row.logoUrl)
        assertEquals("PENDING", row.status)
    }

    @Test
    fun insertConversation_roundTripsTheWhistleColumns() = runTest {
        // Given
        conversationDao.insertConversation(
            createTestConversation(
                id = "whistle",
                type = "WHISTLE",
                status = "PENDING",
                orgId = "org_demo_news",
                logoUrl = "https://mediator.example.org/orgs/org_demo_news/logo.png",
            ),
        )

        // When
        val row = conversationDao.getConversationById("whistle")

        // Then
        assertEquals("org_demo_news", row?.orgId)
        assertEquals("https://mediator.example.org/orgs/org_demo_news/logo.png", row?.logoUrl)
    }

    @Test
    fun insertConversation_leavesTheWhistleColumnsNullForADirectConversation() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation(id = "direct"))

        // When
        val row = conversationDao.getConversationById("direct")

        // Then
        assertNull(row?.orgId)
        assertNull(row?.logoUrl)
    }

    @Test
    fun findAnyConversationCandidates_matchesEveryTypeAndStatus() = runTest {
        // Given the same DID appearing on a direct chat, a group and a pending whistle. Before a
        // whistle accept rebinds onto a DID, it must not already be spoken for anywhere.
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "direct", type = "DIRECT", participants = participantsWith("shared_did")),
                createTestConversation(id = "group", type = "GROUP", participants = participantsWith("shared_did")),
                createTestConversation(
                    id = "whistle",
                    type = "WHISTLE",
                    status = "PENDING",
                    participants = participantsWith("shared_did"),
                ),
            ),
        )

        // When
        val candidates = conversationDao.findAnyConversationCandidates("shared_did")

        // Then no type or status filter, unlike the routing queries
        assertEquals(setOf("direct", "group", "whistle"), candidates.map { it.id }.toSet())
    }

    @Test
    fun findAnyConversationCandidates_returnsNothingForAnUnusedDid() = runTest {
        // Given
        conversationDao.insertConversation(
            createTestConversation(id = "direct", participants = participantsWith("peer_did")),
        )

        // When
        val candidates = conversationDao.findAnyConversationCandidates("fresh_thread_did")

        // Then a thread DID nothing else claims is free to bind
        assertTrue(candidates.isEmpty())
    }

    @Test
    fun findAnyConversationCandidates_readsPercentAndUnderscoreAsPlainCharacters() = runTest {
        // Given one participant DID with a literal `_` and one where the same place holds a letter
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "underscore", participants = participantsWith("did:peer:2.Ez6_abc")),
                createTestConversation(id = "letter", participants = participantsWith("did:peer:2.Ez6Xabc")),
            ),
        )

        // When a peer's DID holds characters a LIKE pattern would read as wildcards
        val underscore = conversationDao.findAnyConversationCandidates("did:peer:2.Ez6_abc")
        val percent = conversationDao.findAnyConversationCandidates("did:peer:2.Ez6%")
        val bareUnderscore = conversationDao.findAnyConversationCandidates("_")

        // Then each matches only a participant list that holds it literally: `_` is not "any one
        // character" and `%` is not "anything"
        assertEquals(listOf("underscore"), underscore.map { it.id })
        assertTrue(percent.isEmpty())
        assertEquals(listOf("underscore"), bareUnderscore.map { it.id })
    }

    @Test
    fun getParticipantsOfOtherConversations_returnsEveryOtherRowOfAnyTypeAndStatus() = runTest {
        // Given a group, a direct chat and a pending whistle
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "group", type = "GROUP", participants = participantsWith("group_member_did")),
                createTestConversation(id = "direct", type = "DIRECT", participants = participantsWith("peer_did")),
                createTestConversation(
                    id = "whistle",
                    type = "WHISTLE",
                    status = "PENDING",
                    participants = participantsWith("opener_did"),
                ),
            ),
        )

        // When the group's roster asks what the rest of the device holds
        val others = conversationDao.getParticipantsOfOtherConversations("group")

        // Then it gets the other two participant lists, and not the group's own
        assertEquals(
            setOf(participantsWith("peer_did"), participantsWith("opener_did")),
            others.toSet(),
        )
    }

    // what the conversation list shows

    @Test
    fun getActiveConversations_includesWhistlesInEveryStatus() = runTest {
        // Given whistles in all three states plus the ordinary conversations around them
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "whistle_pending", type = "WHISTLE", status = "PENDING"),
                createTestConversation(id = "whistle_active", type = "WHISTLE", status = "ACTIVE"),
                createTestConversation(id = "whistle_closed", type = "WHISTLE", status = "CLOSED"),
                createTestConversation(id = "direct_active", type = "DIRECT", status = "ACTIVE"),
                createTestConversation(id = "direct_pending", type = "DIRECT", status = "PENDING"),
            ),
        )

        // When
        val listed = conversationDao.getActiveConversations().first().map { it.id }.toSet()

        // Then a PENDING whistle must be visible - it may never be accepted, and a source who
        // hits send has to see their report - and a CLOSED one must stay readable, which is what
        // the close flow promises. A PENDING *direct* conversation is the scanner's side of an
        // invitation not yet accepted: listed, so the user sees it waiting or expired.
        assertEquals(setOf("whistle_pending", "whistle_active", "whistle_closed", "direct_active", "direct_pending"), listed)
    }

    @Test
    fun getActiveConversations_aGroupWeLeftStaysInTheList() = runTest {
        // Given a group we left (CLOSED) beside an open one, and a closed direct row, which no
        // flow writes but which the query must not pick up by status alone
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "group_active", type = "GROUP", status = "ACTIVE"),
                createTestConversation(id = "group_left", type = "GROUP", status = "CLOSED"),
                createTestConversation(id = "group_pending", type = "GROUP", status = "PENDING"),
                createTestConversation(id = "direct_closed", type = "DIRECT", status = "CLOSED"),
            ),
        )

        // When
        val listed = conversationDao.getActiveConversations().first().map { it.id }.toSet()

        // Then leaving keeps the group and its history in the list, as closing a whistle does
        assertEquals(setOf("group_active", "group_left"), listed)
    }

    @Test
    fun observeUnreadCount_ignoresWhistlesOfEveryStatus() = runTest {
        // Given unread messages in whistles of each status alongside an ordinary chat
        conversationDao.insertConversations(
            listOf(
                createTestConversation(id = "whistle_pending", type = "WHISTLE", status = "PENDING", unreadCount = 2),
                createTestConversation(id = "whistle_active", type = "WHISTLE", status = "ACTIVE", unreadCount = 3),
                createTestConversation(id = "whistle_closed", type = "WHISTLE", status = "CLOSED", unreadCount = 4),
                createTestConversation(id = "direct_active", type = "DIRECT", status = "ACTIVE", unreadCount = 5),
            ),
        )

        // When
        val unread = conversationDao.observeUnreadCount().first()

        // Then this badge belongs to the Chats tab, and whistles live in their own tab; counting
        // them would point the user at a tab where the unread message is not
        assertEquals(5, unread)
    }

    @Test
    fun addMovedMessageActivity_addsTheUnreadCountAndMovesTheTimestampForward() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation(id = "live", unreadCount = 1, timestamp = 1_000L))

        // When messages newer than anything in the conversation move in
        conversationDao.addMovedMessageActivity("live", unreadCount = 2, timestamp = 5_000L)

        // Then
        val row = conversationDao.getConversationById("live")
        assertEquals(3, row?.unreadCount)
        assertEquals(5_000L, row?.timestamp)
    }

    @Test
    fun addMovedMessageActivity_neverMovesTheTimestampBack() = runTest {
        // Given
        conversationDao.insertConversation(createTestConversation(id = "live", unreadCount = 0, timestamp = 9_000L))

        // When older messages move in
        conversationDao.addMovedMessageActivity("live", unreadCount = 1, timestamp = 5_000L)

        // Then the chat list order is kept
        val row = conversationDao.getConversationById("live")
        assertEquals(1, row?.unreadCount)
        assertEquals(9_000L, row?.timestamp)
    }

    /** Participants JSON with the current user plus one peer on [peerDid]. */
    private fun participantsWith(peerDid: String): String = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000},""" +
        """{"userId":"$peerDid","displayName":"Peer","role":"MEMBER","isCurrentUser":false,"joinedAt":1000}]"""

    private fun createTestConversation(
        id: String = "conv_test",
        displayName: String = "Test Conversation",
        participants: String = """[{"userId":"user1","displayName":"User 1","role":"OWNER","isCurrentUser":true,"joinedAt":1000}]""",
        unreadCount: Int = 0,
        isPinned: Boolean = false,
        mutedUntil: Long? = null,
        isArchived: Boolean = false,
        timestamp: Long = System.currentTimeMillis(),
        type: String = "DIRECT",
        status: String = "ACTIVE",
        orgId: String? = null,
        logoUrl: String? = null,
    ): ConversationEntity = ConversationEntity(
        id = id,
        displayName = displayName,
        participants = participants,
        unreadCount = unreadCount,
        isPinned = isPinned,
        mutedUntil = mutedUntil,
        isArchived = isArchived,
        timestamp = timestamp,
        type = type,
        status = status,
        orgId = orgId,
        logoUrl = logoUrl,
    )
}
