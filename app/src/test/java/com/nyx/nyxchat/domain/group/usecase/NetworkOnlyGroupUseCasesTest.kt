package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/** Creating a group, inviting to one and accepting an invite need the mediator: with no socket they fail fast, untouched. */
class NetworkOnlyGroupUseCasesTest {

    private val groupRepository: GroupRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val requireConnection = RequireConnectionUseCase(webSocketRepository, mock())

    @Test
    fun `should refuse to create a group with no connection, before a DID is minted`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        val result = CreateGroupUseCase(groupRepository, requireConnection, mock(), mock(), com.nyx.nyxchat.domain.devices.rootAccess(), com.nyx.nyxchat.domain.devices.maximumMode())("Friends")

        assertTrue(result.exceptionOrNull() is GroupFailure.SocketNotConnected)
        verifyNoInteractions(groupRepository)
    }

    @Test
    fun `should refuse to send a group invite with no connection`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        val result = SendGroupInviteUseCase(groupRepository, requireConnection, com.nyx.nyxchat.domain.devices.rootAccess(), com.nyx.nyxchat.domain.devices.maximumMode())("group-1", "did:key:zContact", "Ana")

        assertTrue(result.exceptionOrNull() is GroupFailure.SocketNotConnected)
        verifyNoInteractions(groupRepository)
    }

    @Test
    fun `should refuse to accept a group invite with no connection, before a group DID is minted`() = runTest {
        whenever(webSocketRepository.awaitConnected(any())).thenReturn(false)

        val result = AcceptGroupInviteUseCase(groupRepository, mock<UserRepository>(), requireConnection, com.nyx.nyxchat.domain.devices.rootAccess())("invite-1")

        assertTrue(result.exceptionOrNull() is GroupFailure.SocketNotConnected)
        verifyNoInteractions(groupRepository)
    }
}
