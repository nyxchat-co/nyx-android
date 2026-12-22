package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.transfer.NoOutgoingAttachments
import com.nyx.nyxchat.data.local.database.dao.ContactDao
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupInviteDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.GroupRosterOutboxDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The text search over stored messages: matched in Kotlin, a page at a time, because SQLite folds
 * the case of ASCII letters only and its LIKE reads `%` and `_` as wildcards.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MessageRepositoryImplSearchTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageDao: MessageDao = mock()
    private val conversationDao: ConversationDao = mock()
    private val groupMemberDao: GroupMemberDao = mock()
    private val groupInviteDao: GroupInviteDao = mock()
    private val groupRosterOutboxDao: GroupRosterOutboxDao = mock()
    private val contactDao: ContactDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val groupRepository: GroupRepository = mock()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    private val repository = MessageRepositoryImpl(
        messageDao = messageDao,
        conversationDao = conversationDao,
        groupMemberDao = groupMemberDao,
        groupInviteDao = groupInviteDao,
        groupRosterOutboxDao = groupRosterOutboxDao,
        contactDao = contactDao,
        naviaManager = naviaManager,
        webSocketRepository = webSocketRepository,
        groupRepository = groupRepository,
        transaction = transaction,
        mediatorAuthAdvertiser = mock(),
        chatDeleteOutboxDao = org.mockito.kotlin.mock(),
        outgoingAttachments = NoOutgoingAttachments,
        whistleWire = com.nyx.nyxchat.data.whistle.NoWhistleWire,
    )

    @Test
    fun `should find a message whatever the case of its letters, in any script`() = runTest {
        // Given
        whenever(messageDao.getSearchPage(any(), any(), any())).thenReturn(
            listOf(
                entity("a", "Šta radiš?", 3L),
                entity("b", "Привет, мир", 2L),
                entity("c", "Über den Wolken", 1L),
            ),
        )

        // When / Then
        assertEquals(listOf("a"), repository.searchMessages("šta").map { it.id })
        assertEquals(listOf("b"), repository.searchMessages("ПРИВЕТ").map { it.id })
        assertEquals(listOf("c"), repository.searchMessages("über").map { it.id })
    }

    @Test
    fun `should read percent, underscore and backslash in the query as plain characters`() = runTest {
        // Given
        whenever(messageDao.getSearchPage(any(), any(), any())).thenReturn(
            listOf(
                entity("percent", "Sale is 50% off", 3L),
                entity("underscore", "see snake_case here", 2L),
                entity("path", "C:\\Users\\me", 1L),
                entity("plain", "50 apples and snakeXcase and Users", 0L),
            ),
        )

        // When / Then
        assertEquals(listOf("percent"), repository.searchMessages("50%").map { it.id })
        assertEquals(listOf("underscore"), repository.searchMessages("snake_case").map { it.id })
        assertEquals(listOf("percent"), repository.searchMessages("%").map { it.id })
        assertEquals(listOf("underscore"), repository.searchMessages("_").map { it.id })
        assertEquals(listOf("path"), repository.searchMessages("\\Users").map { it.id })
    }

    @Test
    fun `should read every page of the history and keep the newest-first order`() = runTest {
        // Given - the first page is full, so another is asked for after its last message
        val firstPage = (1..SEARCH_PAGE_SIZE).map { entity("m$it", if (it == 1) "needle one" else "hay", 10_000L - it) }
        val secondPage = listOf(entity("old", "an old needle", 5L))
        whenever(messageDao.getSearchPage(Long.MAX_VALUE, "", SEARCH_PAGE_SIZE)).thenReturn(firstPage)
        whenever(messageDao.getSearchPage(firstPage.last().timestamp, firstPage.last().id, SEARCH_PAGE_SIZE)).thenReturn(secondPage)

        // When
        val results = repository.searchMessages("needle")

        // Then
        assertEquals(listOf("m1", "old"), results.map { it.id })
        verify(messageDao, times(2)).getSearchPage(any(), any(), any())
    }

    private fun entity(id: String, content: String, timestamp: Long) = MessageEntity(
        id = id,
        wireId = id,
        conversationId = "conversation_1",
        senderId = "did:key:zSomeone",
        content = content,
        timestamp = timestamp,
        status = "SENT",
        type = "TEXT",
    )

    private companion object {
        // Mirrors MessageRepositoryImpl's page size
        const val SEARCH_PAGE_SIZE = 500
    }
}
