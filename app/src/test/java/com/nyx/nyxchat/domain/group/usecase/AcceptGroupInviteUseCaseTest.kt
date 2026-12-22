package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.testUser
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [AcceptGroupInviteUseCase].
 *
 * The display name is resolved here rather than passed in by the UI: the caller has no localized
 * default worth broadcasting, and the old "User" placeholder meant every member of a group could
 * end up with the same name.
 */
class AcceptGroupInviteUseCaseTest {

    private companion object {
        const val INVITE_ID = "invite-uuid-1"
        const val GROUP_ID = "group-uuid-1"
    }

    private val groupRepository: GroupRepository = mock()
    private val userRepository: UserRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock { onBlocking { awaitConnected(any()) } doReturn true }

    private lateinit var useCase: AcceptGroupInviteUseCase

    @Before
    fun setup() {
        useCase = AcceptGroupInviteUseCase(groupRepository, userRepository, RequireConnectionUseCase(webSocketRepository, mock()), com.nyx.nyxchat.domain.devices.rootAccess())
    }

    @Test
    fun `should accept with the display name from the user profile`() = runTest {
        // Given
        whenever(userRepository.getCurrentUser()).thenReturn(user("Bobo"))
        whenever(groupRepository.acceptIncomingInvite(INVITE_ID, "Bobo")).thenReturn(Result.success(GROUP_ID))

        // When
        val result = useCase(INVITE_ID)

        // Then the group conversation id comes back, which is what the UI navigates to
        assertEquals(GROUP_ID, result.getOrNull())
        verify(groupRepository).acceptIncomingInvite(INVITE_ID, "Bobo")
    }

    @Test
    fun `should trim the profile display name before sharing it with the group`() = runTest {
        // Given
        whenever(userRepository.getCurrentUser()).thenReturn(user("  Bobo  "))
        whenever(groupRepository.acceptIncomingInvite(any(), any())).thenReturn(Result.success(GROUP_ID))

        // When
        useCase(INVITE_ID)

        // Then
        verify(groupRepository).acceptIncomingInvite(eq(INVITE_ID), eq("Bobo"))
    }

    @Test
    fun `should accept with a blank name when no profile exists`() = runTest {
        // Given no stored profile — peers fall back to the DID tail rather than a placeholder
        whenever(userRepository.getCurrentUser()).thenReturn(null)
        whenever(groupRepository.acceptIncomingInvite(any(), any())).thenReturn(Result.success(GROUP_ID))

        // When
        val result = useCase(INVITE_ID)

        // Then
        assertTrue(result.isSuccess)
        verify(groupRepository).acceptIncomingInvite(eq(INVITE_ID), eq(""))
    }

    @Test
    fun `should accept with a blank name when reading the profile throws`() = runTest {
        // Given a profile read that blows up — a name is not worth failing an accept over
        whenever(userRepository.getCurrentUser()).thenThrow(IllegalStateException("keystore locked"))
        whenever(groupRepository.acceptIncomingInvite(any(), any())).thenReturn(Result.success(GROUP_ID))

        // When
        val result = useCase(INVITE_ID)

        // Then
        assertTrue(result.isSuccess)
        verify(groupRepository).acceptIncomingInvite(eq(INVITE_ID), eq(""))
    }

    @Test
    fun `should reject a blank invite id without touching the repository`() = runTest {
        // When
        val result = useCase("   ")

        // Then the profile is not even read
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        verify(groupRepository, never()).acceptIncomingInvite(any(), any())
        verify(userRepository, never()).getCurrentUser()
    }

    @Test
    fun `should propagate a repository failure`() = runTest {
        // Given the mediator never ACKed our new group DID
        whenever(userRepository.getCurrentUser()).thenReturn(user("Bobo"))
        whenever(groupRepository.acceptIncomingInvite(any(), any()))
            .thenReturn(Result.failure(IllegalStateException("Timeout waiting for server ACK")))

        // When
        val result = useCase(INVITE_ID)

        // Then
        assertTrue(result.isFailure)
        assertEquals("Timeout waiting for server ACK", result.exceptionOrNull()?.message)
    }

    private fun user(displayName: String) = testUser(displayName)
}
