package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.repository.ConversationLeftovers
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import com.nyx.nyxchat.domain.model.Result as DomainResult

@OptIn(ExperimentalCoroutinesApi::class)
class DeleteConversationUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageRepository: MessageRepository = mock()
    private val groupRepository: GroupRepository = mock { on { observeGroupAdmin(any()) } doReturn flowOf(GroupAdmin()) }
    private val whistleRepository: WhistleRepository = mock()
    private val messageDeletion: MessageDeletionRepository = mock()
    private val flush: FlushControlOutboxUseCase = mock()
    private val useCase = DeleteConversationUseCase(
        messageRepository,
        groupRepository,
        whistleRepository,
        messageDeletion,
        flush,
        TestScope(UnconfinedTestDispatcher()),
    )
    private val leftovers = ConversationLeftovers(blobIds = listOf("blob-1"), hadUnread = false)

    @Test
    fun `should delete conversation and return Success when repository succeeds`() = runTest {
        // When
        val result = useCase("conversation-1")

        // Then
        assertTrue(result is DeleteConversationUseCase.Result.Success)
        verify(messageRepository).deleteConversation("conversation-1")
    }

    @Test
    fun `should return Error without touching repository when id is blank`() = runTest {
        // When
        val result = useCase("   ")

        // Then
        assertEquals(DeleteConversationUseCase.Result.Error(errorType = "BlankConversationId"), result)
        verifyNoInteractions(messageRepository)
        verifyNoInteractions(groupRepository)
    }

    @Test
    fun `should return Error naming only the failure's type when repository throws`() = runTest {
        // Given - The failure's text names a DID
        whenever(messageRepository.deleteConversation("conversation-1"))
            .thenThrow(IllegalStateException("no conversation for did:peer:2.Ez6LSbob"))

        // When
        val result = useCase("conversation-1")

        // Then - The error carries the type, never the text
        assertEquals(DeleteConversationUseCase.Result.Error(errorType = "IllegalStateException"), result)
        assertFalse(result.toString().contains("did:"))
        assertFalse(result.toString().contains("no conversation"))
    }

    @Test
    fun `a chat that is not set up on this device goes from here alone, a group without leaving it`() = runTest {
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        val here = DeleteConversationUseCase(
            messageRepository,
            groupRepository,
            whistleRepository,
            messageDeletion,
            flush,
            TestScope(UnconfinedTestDispatcher()),
            setups = dagger.Lazy { ChatSetups { flowOf(ChatSetup.NOT_SET_UP) } },
        )

        assertTrue(here("group-1", true) is DeleteConversationUseCase.Result.Success)

        verify(messageRepository).deleteConversation("group-1")
        verify(groupRepository, never()).leaveGroup(any(), any(), anyOrNull(), anyOrNull())
        verifyNoInteractions(messageDeletion)
        verifyNoInteractions(flush)
    }

    // Groups (docs/protocols/groups.md, "Leaving and removal")

    @Test
    fun `should pass a group we administer to the longest-standing member who can take over, or to the one chosen`() = runTest {
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.observeGroupAdmin("group-1")).thenReturn(flowOf(GroupAdmin(isUs = true, successors = listOf("did:key:zOld", "did:key:zNew"))))
        whenever(groupRepository.leaveGroup(any(), any(), anyOrNull(), anyOrNull())).thenReturn(Result.success(GroupFanOutResult(sent = 2, queued = 0)))

        // With several chats at once nobody is asked
        useCase("group-1")
        verify(groupRepository).leaveGroup("group-1", successor = "did:key:zOld")

        useCase("group-1", successor = "did:key:zNew")
        verify(groupRepository).leaveGroup("group-1", successor = "did:key:zNew")

        useCase("group-1", forEveryone = true, successor = "did:key:zNew")
        verify(groupRepository).leaveGroup("group-1", eraseMine = true, successor = "did:key:zNew")
    }

    @Test
    fun `should leave an active group before deleting it`() = runTest {
        // Given - An ACTIVE group we are in
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.success(GroupFanOutResult(sent = 2, queued = 0)))

        // When
        val result = useCase("group-1")

        // Then - What is queued goes, then the leave with its outbox, and only then the local delete
        assertTrue(result is DeleteConversationUseCase.Result.Success)
        inOrder(flush, groupRepository, messageRepository) {
            verify(flush).invoke(argThat { this is FlushCause.Chat && conversationId == "group-1" })
            verify(groupRepository).leaveGroup("group-1")
            verify(messageRepository).deleteConversation("group-1")
        }
    }

    @Test
    fun `should keep an active group, history included, when it cannot be left`() = runTest {
        // Given - The leave fails before anything committed: the group is still ours and ACTIVE
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1"))
            .thenReturn(Result.failure(IllegalStateException("leave refused for did:key:zOurs")))

        // When
        val result = useCase("group-1")

        // Then - The error names the leave's failure by type only
        assertEquals(DeleteConversationUseCase.Result.Error(errorType = "IllegalStateException"), result)
        assertFalse(result.toString().contains("did:"))
        verify(messageRepository, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should name a refused leave by the refusal's type`() = runTest {
        // Given - The repository refuses the leave
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.failure(GroupFailure.NotActiveGroup()))

        // When
        val result = useCase("group-1")

        // Then - The type says what happened
        assertEquals(DeleteConversationUseCase.Result.Error(errorType = "NotActiveGroup"), result)
        verify(messageRepository, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should keep a group only the main device leaves, and say that it was that`() = runTest {
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.failure(GroupFailure.AdminOnMainDevice()))

        assertEquals(DeleteConversationUseCase.Result.AdminOnMainDevice, useCase("group-1"))

        verify(messageRepository, never()).deleteConversation(any(), any())
    }

    @Test
    fun `should delete a group whose leave committed even when its leave reported a failure`() = runTest {
        // Given - The first read sees an ACTIVE group; once the leave ran it is CLOSED
        whenever(messageRepository.getConversationById("group-1"))
            .thenReturn(group(ConversationStatus.ACTIVE), group(ConversationStatus.CLOSED))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.failure(IllegalStateException("socket")))

        // When
        val result = useCase("group-1")

        // Then
        assertTrue(result is DeleteConversationUseCase.Result.Success)
        verify(messageRepository).deleteConversation("group-1")
    }

    @Test
    fun `should delete a closed group without leaving it again`() = runTest {
        // Given - A group we already left
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.CLOSED))

        // When
        val result = useCase("group-1")

        // Then
        assertTrue(result is DeleteConversationUseCase.Result.Success)
        verify(groupRepository, never()).leaveGroup(any(), any(), anyOrNull(), anyOrNull())
        verify(messageRepository).deleteConversation("group-1")
    }

    @Test
    fun `should delete an active group we hold no member record for without leaving it`() = runTest {
        // Given - An ACTIVE group conversation with no member row of ours: nothing to leave
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn(null)

        // When
        val result = useCase("group-1")

        // Then
        assertTrue(result is DeleteConversationUseCase.Result.Success)
        verify(groupRepository, never()).leaveGroup(any(), any(), anyOrNull(), anyOrNull())
        verify(messageRepository).deleteConversation("group-1")
    }

    // For everyone

    @Test
    fun `should tell our other devices of a delete for everyone before the chat's rows go`() = runTest {
        val sync: SentSync = mock()
        val telling = DeleteConversationUseCase(messageRepository, groupRepository, whistleRepository, messageDeletion, flush, TestScope(UnconfinedTestDispatcher()), sync = dagger.Lazy { sync })
        whenever(messageRepository.getConversationById("direct-1")).thenReturn(conversation("direct-1", ConversationType.DIRECT, ConversationStatus.ACTIVE))
        whenever(messageDeletion.leftoversOf("direct-1")).thenReturn(leftovers)

        telling("direct-1", forEveryone = true)

        inOrder(sync, messageRepository) {
            verify(sync).chatDeleting("direct-1")
            verify(messageRepository).deleteConversation("direct-1", true)
            verify(sync).chatDeleted("direct-1")
        }
    }

    @Test
    fun `should queue the peer's delete with an active direct chat's delete and flush the outbox`() = runTest {
        whenever(messageRepository.getConversationById("direct-1")).thenReturn(conversation("direct-1", ConversationType.DIRECT, ConversationStatus.ACTIVE))
        whenever(messageDeletion.leftoversOf("direct-1")).thenReturn(leftovers)

        val result = useCase("direct-1", forEveryone = true)

        assertTrue(result is DeleteConversationUseCase.Result.Asked)
        inOrder(messageDeletion, messageRepository, flush) {
            verify(messageDeletion).leftoversOf("direct-1")
            verify(messageRepository).deleteConversation("direct-1", true)
            verify(messageDeletion).clearLeftovers("direct-1", leftovers)
            verify(flush).invoke()
        }
    }

    @Test
    fun `should ask an active group's members to delete our messages when it is left`() = runTest {
        whenever(messageRepository.getConversationById("group-1")).thenReturn(group(ConversationStatus.ACTIVE))
        whenever(groupRepository.getOurGroupDid("group-1")).thenReturn("did:key:zOurs")
        whenever(groupRepository.leaveGroup("group-1", true)).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))
        whenever(messageDeletion.leftoversOf("group-1")).thenReturn(leftovers)

        val result = useCase("group-1", forEveryone = true)

        assertTrue(result is DeleteConversationUseCase.Result.Asked)
        inOrder(groupRepository, messageRepository, messageDeletion) {
            verify(groupRepository).leaveGroup("group-1", true)
            verify(messageRepository).deleteConversation("group-1", false)
            verify(messageDeletion).clearLeftovers("group-1", leftovers)
        }
    }

    @Test
    fun `should delete a whistle only after its organisation took the erase request`() = runTest {
        whenever(messageRepository.getConversationById("whistle-1")).thenReturn(conversation("whistle-1", ConversationType.WHISTLE, ConversationStatus.ACTIVE))
        whenever(messageDeletion.leftoversOf("whistle-1")).thenReturn(leftovers)
        whenever(whistleRepository.eraseAtOrganisation("whistle-1")).thenReturn(DomainResult.Success(Unit))

        val result = useCase("whistle-1", forEveryone = true)

        assertTrue(result is DeleteConversationUseCase.Result.Asked)
        inOrder(whistleRepository, messageDeletion, messageRepository) {
            verify(whistleRepository).eraseAtOrganisation("whistle-1")
            verify(messageDeletion).clearLeftovers("whistle-1", leftovers)
            verify(messageRepository).deleteConversation("whistle-1", false)
        }
    }

    @Test
    fun `should delete nothing and say so when a whistle's organisation cannot be reached`() = runTest {
        whenever(messageRepository.getConversationById("whistle-1")).thenReturn(conversation("whistle-1", ConversationType.WHISTLE, ConversationStatus.PENDING))
        whenever(messageDeletion.leftoversOf("whistle-1")).thenReturn(leftovers)
        whenever(whistleRepository.eraseAtOrganisation("whistle-1")).thenReturn(DomainResult.Error(AppError.NetworkError("down")))

        val result = useCase("whistle-1", forEveryone = true)

        assertEquals(DeleteConversationUseCase.Result.Unreachable, result)
        verify(messageRepository, never()).deleteConversation(any(), any())
        verify(messageDeletion, never()).clearLeftovers(any(), any(), any())
    }

    @Test
    fun `should delete a chat that has no other side to ask as a local delete`() = runTest {
        whenever(messageRepository.getConversationById("direct-1")).thenReturn(conversation("direct-1", ConversationType.DIRECT, ConversationStatus.CLOSED))
        whenever(messageRepository.getConversationById("note-1")).thenReturn(conversation("note-1", ConversationType.NOTE_TO_SELF, ConversationStatus.ACTIVE))

        useCase("direct-1", forEveryone = true)
        useCase("note-1", forEveryone = true)

        verify(messageRepository).deleteConversation("direct-1", false)
        verify(messageRepository).deleteConversation("note-1", false)
        verifyNoInteractions(whistleRepository)
        verifyNoInteractions(flush)
    }

    private fun conversation(id: String, type: ConversationType, status: ConversationStatus) = group(status).copy(id = id, type = type)

    private fun group(status: ConversationStatus) = Conversation(
        id = "group-1",
        name = "Team",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.GROUP,
        status = status,
        avatarUrl = null,
    )

    @Test
    fun `should still delete the blobs and tell the peer when the screen is left while our devices are told`() = runTest {
        val sync: SentSync = mock { onBlocking { chatDeleted("direct-1") } doSuspendableAnswer { awaitCancellation() } }
        val telling = DeleteConversationUseCase(messageRepository, groupRepository, whistleRepository, messageDeletion, flush, TestScope(UnconfinedTestDispatcher(testScheduler)), sync = dagger.Lazy { sync })
        whenever(messageRepository.getConversationById("direct-1")).thenReturn(conversation("direct-1", ConversationType.DIRECT, ConversationStatus.ACTIVE))
        whenever(messageDeletion.leftoversOf("direct-1")).thenReturn(leftovers)

        val screen = launch { telling("direct-1", forEveryone = true) }
        runCurrent()
        screen.cancel()
        runCurrent()

        verify(messageDeletion).clearLeftovers("direct-1", leftovers)
        verify(flush).invoke()
    }
}
