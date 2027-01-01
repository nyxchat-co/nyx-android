package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import kotlin.random.Random

/** Which groups an account delete hands to a next admin, and to whom. */
@OptIn(ExperimentalCoroutinesApi::class)
class HandOverGroupsUseCaseTest {
    private val messages: MessageRepository = mock()
    private val groups: GroupRepository = mock()
    private var maximum = false
    private var mailboxes = emptySet<String>()
    private val useCase = HandOverGroupsUseCase(
        messages,
        groups,
        object : MailboxDids {
            override suspend fun isMailbox(did: String) = did in mailboxes

            override suspend fun withoutMailboxes(dids: List<String>) = dids - mailboxes

            override suspend fun hasAny() = mailboxes.isNotEmpty()
        },
        ChatSpacing({ maximum }, Random(0)),
    )

    private fun group(id: String, admin: GroupAdmin) {
        whenever(groups.observeGroupAdmin(id)).thenReturn(flowOf(admin))
        whenever(groups.getGroupMembers(id)).thenReturn(flowOf(listOf(member("did:b", "Bob"), member("did:c", "Caca"))))
    }

    private fun member(did: String, name: String) = GroupMember(groupDid = did, name = name)

    private fun conversation(id: String, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id,
        "Group $id",
        listOf(Participant("did:us-$id", "", null, ParticipantRole.MEMBER, 0L, true)),
        null,
        0,
        false,
        0L,
        0L,
        ConversationType.GROUP,
        status,
        null,
    )

    private suspend fun chats(vararg conversations: Conversation) {
        whenever(messages.getConversationsIncludingHidden()).thenReturn(flowOf(conversations.toList()))
    }

    @Test
    fun `names the longest standing member who can, and nobody where none can or the group is on a mailbox`() = runTest {
        chats(conversation("able"), conversation("none"), conversation("mailbox"), conversation("theirs"), conversation("alone"), conversation("closed", ConversationStatus.CLOSED))
        group("able", GroupAdmin(isUs = true, successors = listOf("did:c", "did:b")))
        group("none", GroupAdmin(isUs = true, unable = listOf("did:b")))
        group("mailbox", GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("theirs", GroupAdmin(successors = listOf("did:b")))
        group("alone", GroupAdmin(isUs = true))
        mailboxes = setOf("did:us-mailbox")

        assertEquals(
            listOf(Triple("able", "did:c", "Caca"), Triple("none", null, null), Triple("mailbox", null, null)),
            useCase.plan().map { Triple(it.groupId, it.successor, it.successorName) },
        )
    }

    @Test
    fun `hands nothing over at Maximum or on a linked device`() = runTest {
        chats(conversation("g"))
        group("g", GroupAdmin(isUs = true, successors = listOf("did:b"), onMainDevice = false))
        useCase()

        maximum = true
        group("g", GroupAdmin(isUs = true, successors = listOf("did:b")))
        useCase()

        assertEquals(emptyList<AdminGroup>(), useCase.plan())
        verify(groups, never()).leaveGroup(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `leaves only a group with a successor, and waits for the frames that are due but not for those held`() = runTest {
        chats(conversation("sent"), conversation("queued"), conversation("none"))
        group("sent", GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("queued", GroupAdmin(isUs = true, successors = listOf("did:c")))
        group("none", GroupAdmin(isUs = true, unable = listOf("did:b")))
        // One of "sent" is held for later, and one of "queued" could not go yet
        whenever(groups.leaveGroup(eq("sent"), anyOrNull(), anyOrNull(), eq("did:b"))).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 1, held = 1)))
        whenever(groups.leaveGroup(eq("queued"), anyOrNull(), anyOrNull(), eq("did:c"))).thenReturn(Result.success(GroupFanOutResult(sent = 0, queued = 1)))
        whenever(groups.resendPendingLeave(eq("queued"), anyOrNull())).thenReturn(
            Result.success(GroupFanOutResult(sent = 0, queued = 1)),
            Result.success(GroupFanOutResult(sent = 1, queued = 0)),
        )

        useCase()

        verify(groups, never()).leaveGroup(eq("none"), anyOrNull(), anyOrNull(), anyOrNull())
        verify(groups, never()).resendPendingLeave(eq("sent"), anyOrNull())
        verify(groups, times(2)).resendPendingLeave(eq("queued"), anyOrNull())
    }
}
