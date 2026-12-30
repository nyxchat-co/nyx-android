package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.user.usecase.SetGroupPictureUseCase
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The photo chosen while naming a group becomes its picture once the group exists. */
class CreateGroupPictureTest {

    private val group = Conversation(
        id = "group-1",
        name = "Friends",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = ConversationType.GROUP,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )
    private val groupRepository: GroupRepository = mock()
    private val setGroupPicture: SetGroupPictureUseCase = mock()
    private val socket: WebSocketRepository = mock()
    private val createGroup = CreateGroupUseCase(groupRepository, RequireConnectionUseCase(socket, mock()), mock<ApplyDefaultChatTimerUseCase>(), setGroupPicture, com.nyx.nyxchat.domain.devices.rootAccess(), com.nyx.nyxchat.domain.devices.maximumMode())

    @Test
    fun `should set the chosen photo as the group picture`() = runTest {
        whenever(socket.awaitConnected(any())).thenReturn(true)
        whenever(groupRepository.createGroup("Friends")).thenReturn(Result.success(group))

        createGroup("Friends", "content://photo/1")

        verify(setGroupPicture).invoke("group-1", "content://photo/1")
    }

    @Test
    fun `should send no picture when none was chosen`() = runTest {
        whenever(socket.awaitConnected(any())).thenReturn(true)
        whenever(groupRepository.createGroup("Friends")).thenReturn(Result.success(group))

        createGroup("Friends")

        verify(setGroupPicture, never()).invoke(any(), any())
    }
}
