package com.nyx.nyxchat.domain.message.usecase

import com.nyx.nyxchat.domain.auth.EngagedCallHook
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.group.PendingGroupFrameBuffer
import com.nyx.nyxchat.domain.repository.ExpiryResult
import com.nyx.nyxchat.domain.repository.MessageLifetimeRepository
import com.nyx.nyxchat.domain.repository.ViewOnceOpen
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * The in-process timer behind disappearing messages ([RunMessageExpiryUseCase]), in virtual time with
 * a clock that follows it: a pass at session open, a pass when the earliest deadline comes, a
 * deadline that moves, a transfer that holds a message back, a lock that ends it all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunMessageExpiryUseCaseTest {

    private companion object {
        const val START = 1_800_000_000_000L
        const val MINUTE = 60_000L
    }

    private class FakeLifetimes : MessageLifetimeRepository {
        val next = MutableStateFlow<Long?>(null)
        val backlog = MutableStateFlow(0)
        val passes = mutableListOf<Long>()
        var heldBack = 0
        var onPass: (Long) -> Unit = {}
        var clock: () -> Long = { 0 }
        var consumed = 0
        var clocksStarted = 0

        override suspend fun startMissingClocks() {
            clocksStarted++
        }

        override fun observeNextExpiry(): Flow<Long?> = next

        override fun observeViewOnceBacklog(): Flow<Int> = backlog

        override suspend fun expireDue(): ExpiryResult {
            passes += clock()
            onPass(clock())
            return ExpiryResult(expired = 0, heldBack = heldBack)
        }

        override suspend fun openViewOnce(messageId: String) = ViewOnceOpen.REFUSED

        override suspend fun consumeViewOnce(messageId: String) = Unit

        override suspend fun consumeViewOnceBacklog(): Int {
            consumed++
            return 0
        }
    }

    private class FakeFrames : PendingGroupFrameBuffer {
        var pruned = 0

        override suspend fun hold(frame: JSONObject, from: String, wireId: String) = false

        override suspend fun release(groupId: String) = Unit

        override suspend fun pruneExpired() {
            pruned++
        }
    }

    private val pendingFrames = FakeFrames()
    private val groupCalls: GroupCallRepository = mock()
    private val inCall = MutableStateFlow(false)
    private val engagedCall: EngagedCallHook = mock { on { isCallEngaged } doReturn inCall }

    private fun TestScope.clock() = StorageClock { START + testScheduler.currentTime }

    private fun TestScope.useCase(repo: FakeLifetimes, usable: () -> Boolean = { true }): RunMessageExpiryUseCase {
        repo.clock = { START + testScheduler.currentTime }
        return RunMessageExpiryUseCase({ }, { usable() }, dagger.Lazy { repo }, clock(), dagger.Lazy { pendingFrames }, dagger.Lazy { groupCalls }, engagedCall)
    }

    @Test
    fun `should drop the held group frames that aged out when the session opens`() = runTest {
        val job = launch { useCase(FakeLifetimes())() }
        runCurrent()

        assertEquals(1, pendingFrames.pruned)
        job.cancel()
    }

    @Test
    fun `should end the group calls older than twelve hours when the session opens, but not during a call`() = runTest {
        inCall.value = true
        launch { useCase(FakeLifetimes())() }.also { runCurrent() }.cancel()
        verify(groupCalls, never()).expire(any(), any())

        inCall.value = false
        launch { useCase(FakeLifetimes())() }.also { runCurrent() }.cancel()
        verify(groupCalls).expire(START - 12 * 60 * MINUTE, START)
    }

    @Test
    fun `should start the missing clocks when the session opens, before there is any deadline`() = runTest {
        val repo = FakeLifetimes()
        backgroundScope.launch { useCase(repo)() }

        runCurrent()

        assertEquals(1, repo.clocksStarted)
    }

    @Test
    fun `should sweep at once for a deadline that already passed`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START - 5_000
        backgroundScope.launch { useCase(repo)() }

        runCurrent()

        assertEquals(1, repo.passes.size)
    }

    @Test
    fun `should wait for the earliest deadline and then sweep`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START + 5 * MINUTE
        backgroundScope.launch { useCase(repo)() }
        runCurrent()
        assertTrue(repo.passes.isEmpty())

        advanceTimeBy(5 * MINUTE - 1)
        assertTrue("nothing goes early", repo.passes.isEmpty())
        advanceTimeBy(2)

        assertEquals(1, repo.passes.size)
        assertTrue(repo.passes.single() >= START + 5 * MINUTE)
    }

    @Test
    fun `should follow a deadline that moves earlier`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START + 60 * MINUTE
        backgroundScope.launch { useCase(repo)() }
        runCurrent()

        repo.next.value = START + 2 * MINUTE
        advanceTimeBy(2 * MINUTE + 1)

        assertEquals(1, repo.passes.size)
    }

    @Test
    fun `should do nothing while no clock runs`() = runTest {
        val repo = FakeLifetimes()
        backgroundScope.launch { useCase(repo)() }

        advanceTimeBy(10 * 60 * MINUTE)

        assertTrue(repo.passes.isEmpty())
    }

    @Test
    fun `should try a message held back by a transfer again`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START + MINUTE
        repo.heldBack = 1
        backgroundScope.launch { useCase(repo)() }

        advanceTimeBy(MINUTE + 1)
        assertEquals(1, repo.passes.size)
        advanceTimeBy(RunMessageExpiryUseCase.HELD_BACK_RETRY_MS)
        assertEquals(2, repo.passes.size)

        repo.heldBack = 0
        advanceTimeBy(RunMessageExpiryUseCase.HELD_BACK_RETRY_MS)
        assertEquals(3, repo.passes.size)
        advanceTimeBy(10 * MINUTE)
        assertEquals("a clear pass ends the retries", 3, repo.passes.size)
    }

    @Test
    fun `should catch up when the timer was stopped by a sleep`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START + 10 * MINUTE
        // The phone slept through the deadline: the wall clock jumps while the virtual timer stands still
        var jump = 0L
        repo.clock = { START + testScheduler.currentTime + jump }
        backgroundScope.launch { RunMessageExpiryUseCase({ }, { true }, dagger.Lazy { repo }, StorageClock { START + testScheduler.currentTime + jump }, dagger.Lazy { pendingFrames }, dagger.Lazy { groupCalls }, engagedCall)() }
        runCurrent()
        assertTrue(repo.passes.isEmpty())

        jump = 20 * MINUTE
        advanceTimeBy(RunMessageExpiryUseCase.WAKE_SLICE_MS + 1)

        assertEquals("it sweeps within a slice of waking", 1, repo.passes.size)
    }

    @Test
    fun `should not sweep once the session is locked`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START + MINUTE
        var usable = true
        backgroundScope.launch { useCase(repo) { usable }() }
        runCurrent()

        usable = false
        advanceTimeBy(MINUTE + 1)

        assertTrue(repo.passes.isEmpty())
    }

    @Test
    fun `should not start at all when the session is not usable`() = runTest {
        val repo = FakeLifetimes()
        repo.next.value = START - 1
        backgroundScope.launch { useCase(repo) { false }() }

        runCurrent()

        assertTrue(repo.passes.isEmpty())
        assertEquals(0, repo.consumed)
    }

    @Test
    fun `should consume the view-once backlog as it appears`() = runTest {
        val repo = FakeLifetimes()
        backgroundScope.launch { useCase(repo)() }
        runCurrent()
        assertEquals("nothing owed, nothing consumed", 0, repo.consumed)

        repo.backlog.value = 1
        runCurrent()

        assertEquals(1, repo.consumed)
    }
}
