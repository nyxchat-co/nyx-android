package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.repository.GroupRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * [LeaveGroupUseCase]: a blank id never reaches the repository, the control outbox goes out before
 * the leave closes the group, and the leave succeeds once the repository has recorded it, whether
 * or not every frame went out at once.
 */
class LeaveGroupUseCaseTest {

    private val groupRepository: GroupRepository = mock()
    private val flush: FlushControlOutboxUseCase = mock()
    private val useCase = LeaveGroupUseCase(groupRepository, flush)

    @Test
    fun `should refuse a blank group id`() = runTest {
        val result = useCase("  ")

        assertTrue(result.isFailure)
        verify(groupRepository, never()).leaveGroup(any(), any(), anyOrNull(), anyOrNull())
        verify(flush, never()).invoke(anyOrNull())
    }

    @Test
    fun `should send the deletes still owed before the group closes`() = runTest {
        whenever(flush.invoke(anyOrNull())).thenReturn(ControlFlushSummary(sent = 1, dropped = 0, owed = 0))
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        useCase("group-1")

        inOrder(flush, groupRepository) {
            // The person's own act: the group's link is dialled for what is still queued
            verify(flush).invoke(argThat { this is FlushCause.Chat && conversationId == "group-1" })
            verify(groupRepository).leaveGroup("group-1")
        }
    }

    @Test
    fun `should hand the repository the member the admin named to take over`() = runTest {
        whenever(groupRepository.leaveGroup("group-1", successor = "did:key:zBob")).thenReturn(Result.success(GroupFanOutResult(sent = 1, queued = 0)))

        assertTrue(useCase("group-1", successor = "did:key:zBob").isSuccess)
    }

    @Test
    fun `should succeed once the leave is recorded, with frames still queued`() = runTest {
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.success(GroupFanOutResult(sent = 0, queued = 2)))

        assertTrue(useCase("group-1").isSuccess)
    }

    @Test
    fun `should fail when the repository refuses the leave`() = runTest {
        whenever(groupRepository.leaveGroup("group-1")).thenReturn(Result.failure(IllegalStateException("not active")))

        assertTrue(useCase("group-1").isFailure)
    }
}
