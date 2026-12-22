package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.whistle.WhistleTransport
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.domain.whistle.model.WhistleNotice
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** [WhistleThreadLinkUseCase]: why a message of a whistle waits, and what a screen asks of the link. */
@OptIn(ExperimentalCoroutinesApi::class)
class WhistleThreadLinkUseCaseTest {

    private val link = MutableStateFlow<WhistleLinkState>(WhistleLinkState.Idle)
    private val busy = MutableStateFlow<Long?>(null)
    private val transport: WhistleTransport = mock()
    private val repository: WhistleRepository = mock()
    private var now = 1_000_000L
    private var elapsed = 0L

    private fun useCase(): WhistleThreadLinkUseCase {
        whenever(transport.state(CONVERSATION)).thenReturn(link)
        whenever(repository.busyRetryAt(CONVERSATION)).thenReturn(busy)
        return WhistleThreadLinkUseCase(transport, repository, mock(), { now }, { elapsed })
    }

    @Test
    fun `a working link has no notice`() = runTest {
        link.value = WhistleLinkState.Authenticated

        assertNull(useCase().notice(CONVERSATION).first())
    }

    @Test
    fun `a link waiting for Tor says so`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 5L)
        elapsed = 5L

        assertEquals(WhistleNotice.WaitingForTor(stalled = false), useCase().notice(CONVERSATION).first())
    }

    @Test
    fun `a wait for Tor turns stalled after three minutes by the link's clock, and not a moment before`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 1_000L)
        elapsed = 1_000L
        val notices = mutableListOf<WhistleNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { useCase().notice(CONVERSATION).toList(notices) }

        assertEquals(listOf<WhistleNotice?>(WhistleNotice.WaitingForTor(stalled = false)), notices)

        advanceTimeBy(AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS - 1)
        assertEquals("one millisecond short of the delay", 1, notices.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(WhistleNotice.WaitingForTor(stalled = true), notices.last())
        assertEquals(2, notices.size)
    }

    @Test
    fun `a thread opened after a long wait is stalled at once`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 0L)
        elapsed = AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS + 7_000L

        assertEquals(WhistleNotice.WaitingForTor(stalled = true), useCase().notice(CONVERSATION).first())
    }

    @Test
    fun `a wait that ends before the delay never turns stalled`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 0L)
        elapsed = 0L
        val notices = mutableListOf<WhistleNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { useCase().notice(CONVERSATION).toList(notices) }

        advanceTimeBy(AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS / 2)
        link.value = WhistleLinkState.Authenticated
        advanceTimeBy(AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS)

        assertEquals(listOf(WhistleNotice.WaitingForTor(stalled = false), null), notices)
    }

    @Test
    fun `a new wait for Tor starts its three minutes again`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 0L)
        elapsed = 0L
        val notices = mutableListOf<WhistleNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { useCase().notice(CONVERSATION).toList(notices) }

        advanceTimeBy(AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS / 2)
        elapsed = AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS / 2
        link.value = WhistleLinkState.Connecting
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = elapsed)
        advanceTimeBy(AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS - 1)

        assertEquals("the first wait's delay does not fire for the second", WhistleNotice.WaitingForTor(stalled = false), notices.last())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(WhistleNotice.WaitingForTor(stalled = true), notices.last())
    }

    @Test
    fun `a busy newsroom says when it is asked again, and comes before Tor`() = runTest {
        link.value = WhistleLinkState.WaitingForTor(sinceElapsedMs = 5L)
        busy.value = now + 900_000L
        elapsed = 5L

        assertEquals(WhistleNotice.Busy(now + 900_000L), useCase().notice(CONVERSATION).first())
    }

    @Test
    fun `a busy wait that is over says nothing`() = runTest {
        busy.value = now - 1L

        assertNull(useCase().notice(CONVERSATION).first())
    }

    @Test
    fun `pin, unpin and warm-up go to the transport`() {
        val useCase = useCase()

        useCase.pin(CONVERSATION)
        useCase.unpin(CONVERSATION)
        useCase.warmUp()

        verify(transport).pin(CONVERSATION)
        verify(transport).unpin(CONVERSATION)
        verify(transport).warmUp()
    }

    private companion object {
        const val CONVERSATION = "conversation-1"
    }
}
