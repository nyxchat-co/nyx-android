package com.nyx.nyxchat.ui.groupmembers

import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.devices.rootAccess
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class NewGroupViewModelTest {

    @Test
    fun `lists the contacts the member picker lists, and none once the chats close`() = runTest {
        val conversations: GetConversationsUseCase = mock {
            onBlocking { invoke() } doReturn flowOf(
                listOf(chat("ana"), chat("ben", status = ConversationStatus.PENDING), chat("team", type = ConversationType.GROUP)),
            )
        }

        val lists = NewGroupViewModel(conversations, rootAccess(), mock()).candidates.toList()

        assertEquals(listOf("did:peer:ana"), lists.first()!!.map { it.pairwiseDid })
        assertNull(lists.last())
    }

    @Test
    fun `offers no invites while the main device is at Maximum`() {
        val requests: RootRequests = mock()
        val viewModel = NewGroupViewModel(mock(), rootAccess(main = false, requests = requests), mock())
        assertTrue(viewModel.invitesOffered)

        whenever(requests.refusedHere("invite-group")).thenReturn(true)

        assertFalse(viewModel.invitesOffered)
    }

    private fun chat(name: String, type: ConversationType = ConversationType.DIRECT, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = name,
        name = name,
        participants = listOf(person("me", isMe = true), person(name)),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private fun person(name: String, isMe: Boolean = false) = Participant("did:peer:$name", name, null, ParticipantRole.MEMBER, 0L, isMe)
}
