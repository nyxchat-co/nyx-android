package com.nyx.nyxchat.domain.group.usecase

import com.nyx.nyxchat.domain.group.GroupCatchUpSchedule
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase.Companion.KEY_DELETION_GRACE_MS
import com.nyx.nyxchat.domain.group.usecase.RetryPendingGroupFramesUseCase.Companion.MAX_ATTEMPTS_PER_GROUP
import com.nyx.nyxchat.domain.model.GroupFanOutResult
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.whistle.MailboxHold
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Unit tests for [RetryPendingGroupFramesUseCase], the reconnect sweep over the group roster
 * outbox and the leave outbox of the groups we left.
 *
 * The contracts pinned here mirror the message outbox sweep:
 *  1. Groups replay in the order the repository hands them over, which is oldest queue first.
 *  2. A group whose queue never drains is passed over once it has spent its per-process budget,
 *     and gets a clean budget once its roster fully goes out or its queue drains elsewhere.
 *  3. A second sweep asked for while one runs is a no-op.
 *  4. An outage or a cancellation mid-pass charges nobody, so one bad connection cannot exhaust
 *     every group's budget and strand members who would have heard the roster on the next connect.
 *  5. Leaves replay after the rosters, on a budget of their own, and an outage during the rosters
 *     leaves them for the next connect.
 *  6. Removals replay between the rosters and the leaves, on a budget of their own (E4.1b).
 *  7. Every sweep ends by deleting the keys of the ended memberships that ended before its grace
 *     period, whatever the connection did (E4.1a).
 *
 * The budget is private, so it is observed the way the sweep's caller sees it: whether a later
 * sweep still replays the group or reports it as skipped.
 *
 * The repository is a small fake rather than a Mockito mock: replays hand back a `kotlin.Result`,
 * and a `Result` returned from a Mockito answer (`thenAnswer`, `doSuspendableAnswer`) reaches the
 * use case in a shape it cannot read. The sweep's own catch then turns every replay into an empty
 * summary, which reads like a budget bug.
 */
class RetryPendingGroupFramesUseCaseTest {

    private companion object {
        const val OLDEST_GROUP = "group-oldest"
        const val MIDDLE_GROUP = "group-middle"
        const val NEWEST_GROUP = "group-newest"

        val COMPLETE: Result<GroupFanOutResult> = Result.success(GroupFanOutResult(sent = 2, queued = 0))
        val STILL_QUEUED: Result<GroupFanOutResult> = Result.success(GroupFanOutResult(sent = 0, queued = 1))
        val NOTHING_TO_DO = RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 0)
    }

    private val groupRepository = FakeGroupRepository()
    private val webSocketRepository: WebSocketRepository = mock()
    private val connected = MutableStateFlow(true)

    private val useCase = RetryPendingGroupFramesUseCase(groupRepository, webSocketRepository)

    @Before
    fun setup() {
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        runBlocking { whenever(webSocketRepository.hasMailboxRoute(anyOrNull())).thenReturn(false) }
    }

    @Test
    fun `should sweep when the time of a frame queued for later comes`() = runTest {
        val dueAt = System.currentTimeMillis() + 60_000L
        val swept = sweepingAt(dueAt)
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }

        val waiting = launch { swept.sweepWhenDue() }
        advanceTimeBy(50_000L)
        assertEquals(emptyList<String>(), groupRepository.replayed)

        waiting.join()
        assertEquals(listOf(OLDEST_GROUP), groupRepository.replayed)
    }

    @Test
    fun `should sweep a due frame after the sweep that is running, which may have read the queues too early`() = runTest {
        val swept = sweepingAt(System.currentTimeMillis())
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        groupRepository.pendingGroups = {
            if (reads++ == 0) gate.await()
            emptyList()
        }
        val running = launch { swept() }
        runCurrent()

        val waiting = launch { swept.sweepWhenDue() }
        advanceTimeBy(1_000L)
        gate.complete(Unit)
        waiting.join()
        running.join()

        assertEquals(2, reads)
    }

    @Test
    fun `should sweep a frame due in a moment without waiting for one that is held for longer`() = runTest {
        val swept = sweepingAt(System.currentTimeMillis() + 600_000L, System.currentTimeMillis() + 1_000L)
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }

        val waiting = launch { swept.sweepWhenDue() }
        advanceTimeBy(10_000L)

        assertEquals(listOf(OLDEST_GROUP), groupRepository.replayed)
        waiting.cancel()
    }

    @Test
    fun `should charge nothing for a leave that only waits for its time`() = runTest {
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayLeave = { Result.success(GroupFanOutResult(sent = 0, queued = 2, held = 2)) }

        repeat(MAX_ATTEMPTS_PER_GROUP + 1) { useCase() }

        assertEquals(MAX_ATTEMPTS_PER_GROUP + 1, groupRepository.calls.count { it.startsWith("leave:") })
    }

    @Test
    fun `a session on a held mailbox sends what the group owes from it while its link is up`() = runTest {
        var up = false
        val useCase = RetryPendingGroupFramesUseCase(groupRepository, webSocketRepository, mailboxes = MailboxHold(linkUp = { up }) { it == "did:mb:group" })
        groupRepository.pendingGroups = { listOf("group-1") }

        useCase.sessionArrived("did:mb:group")
        useCase.sessionArrived("did:peer:main")
        assertEquals(emptyList<String>(), groupRepository.calls)

        up = true
        useCase.sessionArrived("did:mb:group")

        assertEquals(listOf("roster:group-1"), groupRepository.calls)
    }

    private fun sweepingAt(vararg dueAt: Long) = RetryPendingGroupFramesUseCase(
        groupRepository,
        webSocketRepository,
        object : GroupCatchUpSchedule {
            override fun due() = dueAt.asList().asFlow()

            override fun isJustBack() = false
        },
    )

    @Test
    fun `should finish a leave the app died in before anything is replayed`() = runTest {
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }

        useCase()

        assertEquals(0, groupRepository.replaysBeforeLeaves)
        assertEquals(listOf("roster:$OLDEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should look for the admins whose turn was lost on every sweep`() = runTest {
        useCase()

        assertEquals(1, groupRepository.adminSettlings)
    }

    @Test
    fun `should replay each group with a queued roster in the order the repository hands them over`() = runTest {
        // Given - the repository contract is oldest queue first
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP, NEWEST_GROUP) }
        groupRepository.replay = { COMPLETE }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 2, completed = 2, skipped = 0), summary)
        assertEquals(listOf(OLDEST_GROUP, NEWEST_GROUP), groupRepository.replayed)
    }

    @Test
    fun `should report nothing to do when no roster is queued`() = runTest {
        // Given
        groupRepository.pendingGroups = { emptyList() }

        // When
        val summary = useCase()

        // Then
        assertEquals(NOTHING_TO_DO, summary)
        assertEquals(emptyList<String>(), groupRepository.replayed)
    }

    @Test
    fun `should pass over a group that has spent its retry budget`() = runTest {
        // Given - a group whose roster never gets out, on a connection that holds
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { STILL_QUEUED }

        // When - swept once per attempt in the budget, then once more
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val afterCap = useCase()

        // Then - a queue that can never drain stops costing a pass on every reconnect
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 1), afterCap)
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.replayed.size)
    }

    @Test
    fun `should keep charging a group whose replay fails while the connection holds`() = runTest {
        // Given - the socket is up, so the failure is the group's own
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { Result.failure(IllegalStateException("database locked")) }

        // When
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val afterCap = useCase()

        // Then - a failed replay spends budget just like a partial one
        assertEquals(1, afterCap.skipped)
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.replayed.size)
    }

    @Test
    fun `should carry on to the next group when one group fails on a live connection`() = runTest {
        // Given
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP, NEWEST_GROUP) }
        groupRepository.replay = { groupId -> if (groupId == OLDEST_GROUP) STILL_QUEUED else COMPLETE }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 2, completed = 1, skipped = 0), summary)
    }

    @Test
    fun `should give a group a clean budget once its roster fully goes out`() = runTest {
        // Given - a group that fails until its last budgeted attempt goes out, then queues again
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = {
            if (groupRepository.replayed.size == MAX_ATTEMPTS_PER_GROUP) COMPLETE else STILL_QUEUED
        }

        // When - one full budget, then a second one
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val secondBudget = List(MAX_ATTEMPTS_PER_GROUP) { useCase() }

        // Then - a roster queued again later starts over instead of inheriting a spent budget
        assertTrue(
            "Every sweep of the second budget replays the group: $secondBudget",
            secondBudget.all { it.attempted == 1 && it.skipped == 0 },
        )
        assertEquals(1, useCase().skipped)
    }

    @Test
    fun `should start a group over when its queue drained between sweeps`() = runTest {
        // Given - a failing group that drops out of the outbox once (the accept path delivered it)
        // and is queued again afterwards
        var sweeps = 0
        groupRepository.pendingGroups = {
            sweeps++
            if (sweeps == 3) emptyList() else listOf(OLDEST_GROUP)
        }
        groupRepository.replay = { STILL_QUEUED }

        // When - two charged sweeps, one with nothing queued, then a full budget
        repeat(3) { useCase() }
        val freshBudget = List(MAX_ATTEMPTS_PER_GROUP) { useCase() }

        // Then - the ledger forgot the group while it was not queued
        assertTrue(
            "Every sweep after the drain replays the group: $freshBudget",
            freshBudget.all { it.attempted == 1 && it.skipped == 0 },
        )
    }

    @Test
    fun `should stop the pass and charge nobody when the connection drops mid-sweep`() = runTest {
        // Given - three queued groups and a connection that dies during the first replay
        val groups = listOf(OLDEST_GROUP, MIDDLE_GROUP, NEWEST_GROUP)
        groupRepository.pendingGroups = { groups }
        groupRepository.replay = {
            if (groupRepository.replayed.size == 1) connected.value = false
            STILL_QUEUED
        }

        // When
        val duringOutage = useCase()

        // Then - the other two are never replayed against a socket that is gone
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 0, skipped = 0), duringOutage)
        assertEquals(listOf(OLDEST_GROUP), groupRepository.replayed)

        // And nobody paid for the outage: after reconnecting, every group still has its full budget
        connected.value = true
        val afterReconnect = List(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        assertTrue(
            "Every group is replayed on each sweep of a full budget: $afterReconnect",
            afterReconnect.all { it.attempted == groups.size && it.skipped == 0 },
        )
        assertEquals(groups.size, useCase().skipped)
    }

    @Test
    fun `should charge nobody when the sweep is cancelled mid-group`() = runTest {
        // Given - a replay parked when the connection flaps and collectLatest cancels the sweep
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = {
            if (groupRepository.replayed.size == 1) awaitCancellation()
            STILL_QUEUED
        }
        val cancelledSweep = launch { useCase() }
        runCurrent()

        // When
        cancelledSweep.cancelAndJoin()

        // Then - the lock is free again and the cancelled attempt cost the group nothing
        val afterCancel = List(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        assertTrue(
            "Every sweep after the cancellation replays the group: $afterCancel",
            afterCancel.all { it.attempted == 1 && it.skipped == 0 },
        )
        assertEquals(1, useCase().skipped)
    }

    @Test
    fun `should refuse a second sweep while one is still running`() = runTest {
        // Given - a sweep parked inside the repository read
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        groupRepository.pendingGroups = {
            reads++
            gate.await()
            emptyList()
        }

        // When - a reconnect asks for a second sweep before the first one finishes
        val firstSweep = async { useCase() }
        runCurrent()
        val secondSweep = useCase()

        // Then - the second request is a no-op, not a second pass over the same groups
        assertEquals(NOTHING_TO_DO, secondSweep)

        gate.complete(Unit)
        firstSweep.await()
        assertEquals(1, reads)
    }

    // the leave outbox

    @Test
    fun `should replay the leaves owed after the rosters`() = runTest {
        // Given - one group with a queued roster and two groups we left with a queued leave
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { COMPLETE }
        groupRepository.pendingLeaveGroups = { listOf(MIDDLE_GROUP, NEWEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val summary = useCase()

        // Then - every queue is counted, the roster first
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 3, completed = 3, skipped = 0), summary)
        assertEquals(listOf("roster:$OLDEST_GROUP", "leave:$MIDDLE_GROUP", "leave:$NEWEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should replay a leave when no roster is queued`() = runTest {
        // Given
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 1, skipped = 0), summary)
        assertEquals(listOf("leave:$OLDEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should give a leave queue a budget of its own`() = runTest {
        // Given - the same group owes a roster and a leave that never get out
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { STILL_QUEUED }
        groupRepository.replayLeave = { STILL_QUEUED }

        // When - swept once per attempt in the budget, then once more
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val afterCap = useCase()

        // Then - each queue was replayed its full budget, neither spent the other's
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 2), afterCap)
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("roster:") })
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("leave:") })
    }

    @Test
    fun `should leave the leaves for the next connect when the connection drops during the rosters`() = runTest {
        // Given - the connection dies during the roster replay
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = {
            connected.value = false
            STILL_QUEUED
        }
        groupRepository.pendingLeaveGroups = { listOf(NEWEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val duringOutage = useCase()

        // Then - no leave goes against a socket that is gone
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 0, skipped = 0), duringOutage)
        assertEquals(listOf("roster:$OLDEST_GROUP"), groupRepository.calls)

        // And the next connect sends it
        connected.value = true
        groupRepository.replay = { COMPLETE }
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 2, completed = 2, skipped = 0), useCase())
    }

    @Test
    fun `should give a leave queue a clean budget once it drains`() = runTest {
        // Given - a leave that fails until its last budgeted attempt goes out
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayLeave = {
            if (groupRepository.calls.size == MAX_ATTEMPTS_PER_GROUP) COMPLETE else STILL_QUEUED
        }
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }

        // When - the group owes a leave again (left again under a new group DID)
        groupRepository.replayLeave = { STILL_QUEUED }
        val secondBudget = List(MAX_ATTEMPTS_PER_GROUP) { useCase() }

        // Then
        assertTrue(
            "Every sweep of the second budget replays the leave: $secondBudget",
            secondBudget.all { it.attempted == 1 && it.skipped == 0 },
        )
    }

    @Test
    fun `should survive a repository failure without taking the connection down with it`() = runTest {
        // Given
        groupRepository.pendingGroups = { throw IllegalStateException("database locked") }

        // When
        val summary = useCase()

        // Then - the sweep swallows it: a broken outbox must not break reconnection
        assertEquals(NOTHING_TO_DO, summary)
    }

    // the remove outbox

    @Test
    fun `should replay the removals owed between the rosters and the leaves`() = runTest {
        // Given - a group owing a roster, one owing a removal, and one owing a leave
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { COMPLETE }
        groupRepository.pendingRemoveGroups = { listOf(MIDDLE_GROUP) }
        groupRepository.replayRemove = { COMPLETE }
        groupRepository.pendingLeaveGroups = { listOf(NEWEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val summary = useCase()

        // Then - a member takes a removal before the leave of the one who sent it
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 3, completed = 3, skipped = 0), summary)
        assertEquals(listOf("roster:$OLDEST_GROUP", "remove:$MIDDLE_GROUP", "leave:$NEWEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should leave the leaves for the next connect when the connection drops during the removals`() = runTest {
        // Given - the connection dies during the removal replay
        groupRepository.pendingRemoveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayRemove = {
            connected.value = false
            STILL_QUEUED
        }
        groupRepository.pendingLeaveGroups = { listOf(NEWEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val duringOutage = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 0, skipped = 0), duringOutage)
        assertEquals(listOf("remove:$OLDEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should give a remove queue a budget of its own`() = runTest {
        // Given - the same group owes a removal and a leave that never get out
        groupRepository.pendingRemoveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayRemove = { STILL_QUEUED }
        groupRepository.replayLeave = { STILL_QUEUED }

        // When
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val afterCap = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 2), afterCap)
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("remove:") })
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("leave:") })
    }

    // the invite answer outbox

    @Test
    fun `should replay the invite answers owed after the rosters and before the removals`() = runTest {
        // Given - one group owing each of the four
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { COMPLETE }
        groupRepository.pendingAnswerGroups = { listOf(MIDDLE_GROUP) }
        groupRepository.replayAnswer = { COMPLETE }
        groupRepository.pendingRemoveGroups = { listOf(MIDDLE_GROUP) }
        groupRepository.replayRemove = { COMPLETE }
        groupRepository.pendingLeaveGroups = { listOf(NEWEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 4, completed = 4, skipped = 0), summary)
        assertEquals(
            listOf("roster:$OLDEST_GROUP", "answer:$MIDDLE_GROUP", "remove:$MIDDLE_GROUP", "leave:$NEWEST_GROUP"),
            groupRepository.calls,
        )
    }

    @Test
    fun `should replay an invite answer when nothing else is queued`() = runTest {
        // Given
        groupRepository.pendingAnswerGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayAnswer = { COMPLETE }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 1, skipped = 0), summary)
        assertEquals(listOf("answer:$OLDEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should leave the removals for the next connect when the connection drops during the answers`() = runTest {
        // Given - the connection dies during the answer replay
        groupRepository.pendingAnswerGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayAnswer = {
            connected.value = false
            STILL_QUEUED
        }
        groupRepository.pendingRemoveGroups = { listOf(NEWEST_GROUP) }
        groupRepository.replayRemove = { COMPLETE }

        // When
        val duringOutage = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 0, skipped = 0), duringOutage)
        assertEquals(listOf("answer:$OLDEST_GROUP"), groupRepository.calls)
    }

    @Test
    fun `should give an invite answer queue a budget of its own`() = runTest {
        // Given - the same group owes an answer and a removal that never get out
        groupRepository.pendingAnswerGroups = { listOf(OLDEST_GROUP) }
        groupRepository.pendingRemoveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayAnswer = { STILL_QUEUED }
        groupRepository.replayRemove = { STILL_QUEUED }

        // When
        repeat(MAX_ATTEMPTS_PER_GROUP) { useCase() }
        val afterCap = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 0, completed = 0, skipped = 2), afterCap)
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("answer:") })
        assertEquals(MAX_ATTEMPTS_PER_GROUP, groupRepository.calls.count { it.startsWith("remove:") })
    }

    // the keys of ended memberships

    @Test
    fun `should delete the keys of ended memberships after the replays, sparing the grace period`() = runTest {
        // Given
        groupRepository.pendingLeaveGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replayLeave = { COMPLETE }
        val before = System.currentTimeMillis()

        // When
        useCase()
        val after = System.currentTimeMillis()

        // Then - once, after the leave, with a cutoff the grace period before the sweep
        assertEquals(listOf("leave:$OLDEST_GROUP"), groupRepository.calls)
        assertEquals(listOf(1), groupRepository.replaysBeforeKeys)
        val cutoff = groupRepository.keyCutoffs.single()
        assertTrue("cutoff $cutoff", cutoff in (before - KEY_DELETION_GRACE_MS)..(after - KEY_DELETION_GRACE_MS))
    }

    @Test
    fun `should delete the keys of ended memberships with nothing queued, and after a lost connection`() = runTest {
        // When - one sweep with nothing queued, one whose connection drops mid-pass
        useCase()
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = {
            connected.value = false
            STILL_QUEUED
        }
        useCase()

        // Then - deleting keys needs no connection, so both sweeps did it
        assertEquals(2, groupRepository.keyCutoffs.size)
    }

    @Test
    fun `should keep the summary of the replays when deleting keys fails`() = runTest {
        // Given
        groupRepository.pendingGroups = { listOf(OLDEST_GROUP) }
        groupRepository.replay = { COMPLETE }
        groupRepository.deleteKeys = { Result.failure(IllegalStateException("database locked")) }

        // When
        val summary = useCase()

        // Then
        assertEquals(RetryPendingGroupFramesUseCase.Summary(attempted = 1, completed = 1, skipped = 0), summary)
    }

    /**
     * The seven [GroupRepository] calls the sweep makes, scripted per test. Everything else is
     * delegated to a mock the sweep never touches.
     */
    private class FakeGroupRepository(
        unused: GroupRepository = mock(),
    ) : GroupRepository by unused {

        var pendingGroups: suspend () -> List<String> = { emptyList() }
        var adminSettlings = 0
        var replay: suspend (groupId: String) -> Result<GroupFanOutResult> = { STILL_QUEUED }
        var pendingLeaveGroups: suspend () -> List<String> = { emptyList() }
        var replayLeave: suspend (groupId: String) -> Result<GroupFanOutResult> = { STILL_QUEUED }
        var pendingRemoveGroups: suspend () -> List<String> = { emptyList() }
        var replayRemove: suspend (groupId: String) -> Result<GroupFanOutResult> = { STILL_QUEUED }
        var pendingAnswerGroups: suspend () -> List<String> = { emptyList() }
        var replayAnswer: suspend (groupId: String) -> Result<GroupFanOutResult> = { STILL_QUEUED }
        var deleteKeys: suspend (endedBefore: Long) -> Result<Int> = { Result.success(0) }

        /** The cutoff of every deletion of ended memberships' keys, in call order. */
        val keyCutoffs = mutableListOf<Long>()

        /** How many replays [calls] held when each deletion of ended memberships' keys ran. */
        val replaysBeforeKeys = mutableListOf<Int>()
        var replaysBeforeLeaves: Int? = null

        /** Every group whose roster was replayed, in call order. */
        val replayed = mutableListOf<String>()

        /** Every replay of any queue, in call order, as `roster:<group>`, `answer:<group>`, `remove:<group>` or `leave:<group>`. */
        val calls = mutableListOf<String>()

        override suspend fun getGroupsWithPendingRoster(): List<String> = pendingGroups()

        override suspend fun resendPendingRoster(groupId: String, from: String?): Result<GroupFanOutResult> {
            replayed += groupId
            calls += "roster:$groupId"
            return replay(groupId)
        }

        override suspend fun getGroupsWithPendingLeave(): List<String> = pendingLeaveGroups()

        override suspend fun resendPendingLeave(groupId: String, from: String?): Result<GroupFanOutResult> {
            calls += "leave:$groupId"
            return replayLeave(groupId)
        }

        override suspend fun getGroupsWithPendingRemove(): List<String> = pendingRemoveGroups()

        override suspend fun resendPendingRemove(groupId: String, from: String?): Result<GroupFanOutResult> {
            calls += "remove:$groupId"
            return replayRemove(groupId)
        }

        override suspend fun getGroupsWithPendingInviteAnswer(): List<String> = pendingAnswerGroups()

        override suspend fun resendPendingInviteAnswer(groupId: String, from: String?): Result<GroupFanOutResult> {
            calls += "answer:$groupId"
            return replayAnswer(groupId)
        }

        override suspend fun settleAdmins() {
            adminSettlings++
        }

        override suspend fun finishLeaves(from: String?) {
            replaysBeforeLeaves = calls.size
        }

        override suspend fun deleteKeysOfEndedMemberships(endedBefore: Long): Result<Int> {
            replaysBeforeKeys += calls.size
            keyCutoffs += endedBefore
            return deleteKeys(endedBefore)
        }
    }
}
