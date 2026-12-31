package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.constants.AppConstants.Invite.UNCONFIRMED_ACCEPT_RETRY_DELAY_MS
import com.nyx.nyxchat.domain.control.usecase.ApplyDefaultChatTimerUseCase
import com.nyx.nyxchat.domain.control.usecase.OwePeerProfileUseCase
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [ResumeUnconfirmedInviteAcceptsUseCase]: it hands the work to the repository,
 * keeps a failure from stopping the rest of the outbox replay, and lets cancellation through.
 * While its connection lasts, it tries again a fixed delay after each accept that goes
 * unconfirmed, and only then. Each accept a pass commits asks for our features to go to its peer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ResumeUnconfirmedInviteAcceptsUseCaseTest {

    private val inviteRepository: InviteRepository = mock()
    private val applyDefaultChatTimer: ApplyDefaultChatTimerUseCase = mock()
    private val owePeerProfile: OwePeerProfileUseCase = mock()
    private val useCase = ResumeUnconfirmedInviteAcceptsUseCase(inviteRepository, applyDefaultChatTimer, owePeerProfile, TestScope(UnconfinedTestDispatcher()))

    /** Stands in for the repository's cue, with the same buffer. */
    private val unconfirmed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Test
    fun `should resume the accepts the repository has recorded`() = runTest {
        // Given
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenReturn(1)

        // When
        useCase()

        // Then
        verify(inviteRepository).resumeUnconfirmedAccepts(any())
    }

    @Test
    fun `should settle the timer and the profile for each accept a pass commits`() = runTest {
        // Given
        inviteRepository.stub {
            onBlocking { resumeUnconfirmedAccepts(any()) } doSuspendableAnswer { invocation ->
                val onCommitted = invocation.getArgument<(String) -> Unit>(0)
                onCommitted("conversation-1")
                onCommitted("conversation-2")
                2
            }
        }

        // When
        useCase()

        // Then
        verify(applyDefaultChatTimer).invoke("conversation-1", byPerson = false)
        verify(applyDefaultChatTimer).invoke("conversation-2", byPerson = false)
        verify(owePeerProfile).invoke("conversation-1", true)
        verify(owePeerProfile).invoke("conversation-2", true)
    }

    @Test
    fun `should swallow a failure so the rest of the outbox still replays`() = runTest {
        // Given
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenThrow(IllegalStateException("store unavailable"))

        // When / Then - returns normally
        useCase()
    }

    @Test
    fun `should propagate cancellation of the outbox replay`() = runTest {
        // Given - the connection drops and collectLatest cancels the replay
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenThrow(CancellationException("connection dropped"))

        // When
        val outcome = runCatching { useCase() }

        // Then
        assertTrue("Expected CancellationException but was $outcome", outcome.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `should run one pass at once and no more while every accept is confirmed`() = runTest {
        // Given
        whenever(inviteRepository.unconfirmedAccepts).thenReturn(unconfirmed)
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenReturn(0)

        // When the connection holds for a long time
        backgroundScope.launch { useCase.resumeUntilCancelled() }
        runCurrent()
        advanceTimeBy(10 * UNCONFIRMED_ACCEPT_RETRY_DELAY_MS)

        // Then there is no polling: one pass, on connect
        verify(inviteRepository, times(1)).resumeUnconfirmedAccepts(any())
    }

    @Test
    fun `should try again after the retry delay when an accept goes unconfirmed`() = runTest {
        // Given
        whenever(inviteRepository.unconfirmedAccepts).thenReturn(unconfirmed)
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenReturn(0)
        backgroundScope.launch { useCase.resumeUntilCancelled() }
        runCurrent()

        // When an accept from the modal goes unconfirmed on the socket that stays up
        unconfirmed.tryEmit(Unit)
        runCurrent()

        // Then a pass follows the retry delay, not before
        advanceTimeBy(UNCONFIRMED_ACCEPT_RETRY_DELAY_MS - 1)
        verify(inviteRepository, times(1)).resumeUnconfirmedAccepts(any())
        advanceTimeBy(2)
        verify(inviteRepository, times(2)).resumeUnconfirmedAccepts(any())
    }

    @Test
    fun `should retry an accept its own first pass leaves unconfirmed`() = runTest {
        // Given a first pass whose accept goes unconfirmed, cueing a retry while it runs
        whenever(inviteRepository.unconfirmedAccepts).thenReturn(unconfirmed)
        var passes = 0
        inviteRepository.stub {
            onBlocking { resumeUnconfirmedAccepts(any()) } doSuspendableAnswer {
                passes++
                if (passes == 1) unconfirmed.tryEmit(Unit)
                0
            }
        }

        // When
        backgroundScope.launch { useCase.resumeUntilCancelled() }
        runCurrent()
        advanceTimeBy(UNCONFIRMED_ACCEPT_RETRY_DELAY_MS + 1)

        // Then the cue was not missed, and the second pass ends the retries
        assertTrue("Expected 2 passes but was $passes", passes == 2)
        advanceTimeBy(10 * UNCONFIRMED_ACCEPT_RETRY_DELAY_MS)
        assertTrue("Expected no more passes but was $passes", passes == 2)
    }

    @Test
    fun `should stop retrying when cancelled with its connection`() = runTest {
        // Given
        whenever(inviteRepository.unconfirmedAccepts).thenReturn(unconfirmed)
        whenever(inviteRepository.resumeUnconfirmedAccepts(any())).thenReturn(0)
        val outbox = backgroundScope.launch { useCase.resumeUntilCancelled() }
        runCurrent()
        unconfirmed.tryEmit(Unit)
        runCurrent()

        // When the connection drops during the retry delay
        outbox.cancel()
        advanceTimeBy(2 * UNCONFIRMED_ACCEPT_RETRY_DELAY_MS)

        // Then the retry is left to the next connect
        verify(inviteRepository, times(1)).resumeUnconfirmedAccepts(any())
    }
}
