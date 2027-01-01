package com.nyx.nyxchat.domain.account

import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.rebind.GroupMoveLeave
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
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
    private val groups: GroupRepository = mock {
        onBlocking { getGroupsWithPendingLeave() } doReturn emptyList()
    }
    private var maximum = false
    private var main = true
    private var mailboxes = emptySet<String>()
    private var moving = emptySet<String>()
    private var onLook: (String) -> Unit = {}
    private val useCase = HandOverGroupsUseCase(
        messages,
        groups,
        object : MailboxDids {
            override suspend fun isMailbox(did: String) = did in mailboxes

            override suspend fun withoutMailboxes(dids: List<String>) = dids - mailboxes

            override suspend fun hasAny() = mailboxes.isNotEmpty()
        },
        ChatSpacing({ maximum }, Random(0)),
        object : LinkedDevices by LinkedDevices.Single {
            override suspend fun isMain() = main
        },
        object : GroupMoveLeave by GroupMoveLeave.None {
            override suspend fun ownMoveEnds(groupId: String): List<String> {
                onLook(groupId)
                return if (groupId in moving) listOf("did:old", "did:new") else emptyList()
            }
        },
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

    private suspend fun left(groupId: String, successor: String) = verify(groups).leaveGroup(eq(groupId), anyOrNull(), anyOrNull(), eq(successor))

    private suspend fun neverLeft(groupId: String) = verify(groups, never()).leaveGroup(eq(groupId), anyOrNull(), anyOrNull(), anyOrNull())

    private suspend fun owing(groupId: String, from: String, vararg answers: GroupFanOutResult) {
        whenever(groups.getPendingLeaveDids(groupId)).thenReturn(listOf(from))
        whenever(groups.resendPendingLeave(eq(groupId), anyOrNull()))
            .thenReturn(Result.success(answers.first()), *answers.drop(1).map { Result.success(it) }.toTypedArray())
    }

    private val sent = GroupFanOutResult(sent = 1, queued = 0)
    private val unsent = GroupFanOutResult(sent = 0, queued = 1)

    @Test
    fun `names the longest standing member who can, and nobody where none can or the group may not speak`() = runTest {
        val ids = listOf("able", "none", "mailbox", "moving", "unknown", "theirs", "alone")
        val unknown = conversation("unknown").copy(participants = emptyList())
        chats(*ids.map { if (it == "unknown") unknown else conversation(it) }.toTypedArray(), conversation("closed", ConversationStatus.CLOSED))
        for (id in ids) group(id, GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("able", GroupAdmin(isUs = true, successors = listOf("did:c", "did:b")))
        group("none", GroupAdmin(isUs = true, unable = listOf("did:b")))
        group("theirs", GroupAdmin(successors = listOf("did:b")))
        group("alone", GroupAdmin(isUs = true))
        mailboxes = setOf("did:us-mailbox")
        moving = setOf("moving")

        assertEquals(
            listOf(Triple("able", "did:c", "Caca"), Triple("none", null, null), Triple("mailbox", null, null), Triple("moving", null, null), Triple("unknown", null, null)),
            useCase.plan().map { Triple(it.groupId, it.successor, it.successorName) },
        )
    }

    @Test
    fun `hands nothing over and sends no owed leave at Maximum or on a linked device`() = runTest {
        chats(conversation("g"))
        group("g", GroupAdmin(isUs = true, successors = listOf("did:b")))
        whenever(groups.getGroupsWithPendingLeave()).thenReturn(listOf("owed"))
        owing("owed", "did:us-owed", sent)
        val planned = useCase.plan()

        for ((atMaximum, onMain) in listOf(true to true, false to false)) {
            maximum = atMaximum
            main = onMain
            useCase(planned)
            assertEquals(emptyList<AdminGroup>(), useCase.plan())
        }

        neverLeft("g")
        verify(groups, never()).resendPendingLeave(anyOrNull(), anyOrNull())
    }

    @Test
    fun `leaves only a group with a successor, and waits for the frames that are due but not for those held`() = runTest {
        chats(conversation("g"), conversation("none"))
        group("g", GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("none", GroupAdmin(isUs = true, unable = listOf("did:b")))
        whenever(groups.getGroupsWithPendingLeave()).thenReturn(listOf("held", "queued"))
        owing("held", "did:us-held", GroupFanOutResult(sent = 1, queued = 1, held = 1))
        owing("queued", "did:us-queued", unsent, sent)

        useCase(useCase.plan())

        left("g", "did:b")
        neverLeft("none")
        verify(groups, times(1)).resendPendingLeave(eq("held"), anyOrNull())
        verify(groups, times(2)).resendPendingLeave(eq("queued"), anyOrNull())
    }

    @Test
    fun `a try after a failed one waits for the leaves the first one queued, though it plans none`() = runTest {
        chats(conversation("g", ConversationStatus.CLOSED))
        whenever(groups.getGroupsWithPendingLeave()).thenReturn(listOf("g"))
        owing("g", "did:us-g", unsent, unsent, sent)

        useCase(useCase.plan())

        verify(groups, times(3)).resendPendingLeave(eq("g"), anyOrNull())
    }

    @Test
    fun `a group that went onto a mailbox or began to move after the plan sends nothing`() = runTest {
        chats(conversation("a"), conversation("moving"), conversation("mailbox"))
        for (id in listOf("a", "moving", "mailbox")) group(id, GroupAdmin(isUs = true, successors = listOf("did:b")))
        whenever(groups.getGroupsWithPendingLeave()).thenReturn(listOf("owed-moving", "owed-mailbox"))
        owing("owed-moving", "did:us-owed", sent)
        owing("owed-mailbox", "did:us-owed-box", sent)
        val planned = useCase.plan()
        moving = setOf("moving", "owed-moving")
        mailboxes = setOf("did:us-mailbox", "did:us-owed-box")

        useCase(planned)

        left("a", "did:b")
        neverLeft("moving")
        neverLeft("mailbox")
        verify(groups, never()).resendPendingLeave(anyOrNull(), anyOrNull())
    }

    @Test
    fun `a leave of this try is still known once the database has closed, and a read that fails says nothing`() = runTest {
        chats(conversation("g"), conversation("refused"))
        group("g", GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("refused", GroupAdmin(isUs = true, successors = listOf("did:b")))
        whenever(groups.leaveGroup(eq("g"), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(Result.success(sent))
        whenever(groups.leaveGroup(eq("refused"), anyOrNull(), anyOrNull(), anyOrNull())).thenReturn(Result.failure(GroupFailure.NotActiveGroup()))
        val planned = useCase.plan()
        useCase(planned)
        // As a lock does it: what is watched ends with nothing
        whenever(groups.observeGroupAdmin("g")).thenReturn(emptyFlow())
        whenever(groups.observeGroupAdmin("refused")).thenReturn(emptyFlow())
        whenever(groups.observeGroupAdmin("closed")).thenReturn(flow { error("closed") })

        assertTrue(useCase.anyLeft(planned))
        assertFalse(useCase.anyLeft(planned.filter { it.groupId == "refused" }))
        assertFalse(useCase.anyLeft(listOf(planned.first().copy(groupId = "closed"))))
    }

    @Test
    fun `no further group is left once the delete has given up`() = runTest {
        chats(conversation("first"), conversation("second"))
        group("first", GroupAdmin(isUs = true, successors = listOf("did:b")))
        group("second", GroupAdmin(isUs = true, successors = listOf("did:b")))
        val planned = useCase.plan()
        lateinit var handing: Job
        // The delete gives up while the second group is looked at, with nothing after the look that would notice
        onLook = { if (it == "second") handing.cancel() }

        handing = launch { useCase(planned) }
        advanceUntilIdle()

        left("first", "did:b")
        neverLeft("second")
    }
}
