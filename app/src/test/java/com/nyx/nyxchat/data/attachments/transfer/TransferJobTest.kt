package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.AppLockPolicy
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.security.usecase.GetAppLockTimeoutUseCase
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.AppLockObserver
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * [TransferJob], the body the worker, the upload job and the preparation share (`docs/protocols/attachments.md`, "On the device"):
 * the session check before anything else, the foreground start through its seam, and what
 * each pass result tells the platform. A refused foreground start is the API 31–33 background
 * case, where WorkManager's `setForeground` throws `ForegroundServiceStartNotAllowedException`,
 * an `IllegalStateException`; Robolectric has no cached level there, so the seam throws it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransferJobTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val resolved = mutableListOf<String>()
    private val manager: TransferManager = mock()
    private val foregroundStarts = mutableListOf<TransferPhase>()

    private val store: TransferStore = mock()
    private val runner: TransferRunner = mock()

    private fun unfinished(uploadable: Boolean, itemsLeft: Boolean = true) = TransferStore.UnfinishedWork(preparing = false, uploadable = uploadable, uploadBytes = 0, sends = true, notes = false, itemsLeft = itemsLeft)

    private fun job(usable: Boolean, result: TransferPassResult = TransferPassResult.Done): TransferJob {
        runner.stub { onBlocking { run(any(), anyOrNull(), any()) } doReturn result }
        return TransferJob(
            session = { usable },
            runner = dagger.Lazy {
                resolved += "TransferRunner"
                runner
            },
            manager = dagger.Lazy {
                resolved += "TransferManager"
                manager
            },
            store = dagger.Lazy { store },
        )
    }

    private fun throwingJob(): TransferJob {
        runner.stub { onBlocking { run(any(), anyOrNull(), any()) } doThrow IllegalStateException("storage") }
        return TransferJob(session = { true }, runner = dagger.Lazy { runner }, manager = dagger.Lazy { manager }, store = dagger.Lazy { store })
    }

    @Test
    fun `should end at once, building nothing and showing nothing, without a usable session`() = runTest {
        // When
        val outcome = job(usable = false).run(setOf(TransferPhase.UPLOAD)) { foregroundStarts += it }

        // Then
        assertEquals(TransferJobOutcome.NO_SESSION, outcome)
        assertEquals(emptyList<String>(), resolved)
        assertEquals(emptyList<TransferPhase>(), foregroundStarts)
    }

    @Test
    fun `should end in a process nobody unlocked, by the app lock's own check`() = runTest {
        // Given - a cold process the system started for a job: no PIN, so no session
        val authentication: AuthenticationStateManager = mock()
        val appLock = AppLockObserver(authentication, AppLockPolicy(), mock<NavigationHandler>(), mock<GetAppLockTimeoutUseCase>(), mock<AppLockAlarm>(), mock<PresenceCheck>())
        val job = TransferJob(
            session = appLock,
            runner = dagger.Lazy { runner },
            manager = dagger.Lazy { error("built the manager") },
            store = dagger.Lazy { error("built the store") },
        )

        // When / Then
        assertEquals(TransferJobOutcome.NO_SESSION, job.run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { foregroundStarts += it })
        assertEquals(emptyList<TransferPhase>(), foregroundStarts)
    }

    @Test
    fun `should checkpoint and wait for the next foregrounding when the foreground start is refused`() = runTest {
        // Given
        val job = job(usable = true)

        // When - setForeground from the background on API 31-33
        val outcome = job.run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { throw IllegalStateException("ForegroundServiceStartNotAllowedException") }

        // Then - no pass ran; the manager reschedules at the next foregrounding
        assertEquals(TransferJobOutcome.FOREGROUND_REFUSED, outcome)
        assertEquals(listOf("TransferManager"), resolved)
        verify(manager).rescheduleLater()
    }

    @Test
    fun `should put the notification of the first phase up before the pass`() = runTest {
        // When
        job(usable = true).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { foregroundStarts += it }

        // Then
        assertEquals(TransferPhase.PREPARE, foregroundStarts.first())
    }

    @Test
    fun `should tell the platform what each pass came to`() = runTest {
        assertEquals(TransferJobOutcome.DONE, job(true, TransferPassResult.Done).run(setOf(TransferPhase.UPLOAD)) { })
        assertEquals(TransferJobOutcome.RETRY, job(true, TransferPassResult.Retry(30_000)).run(setOf(TransferPhase.UPLOAD)) { })
        assertEquals(TransferJobOutcome.STOPPED, job(true, TransferPassResult.Stopped).run(setOf(TransferPhase.UPLOAD)) { })
        assertEquals(TransferJobOutcome.NO_SESSION, job(true, TransferPassResult.NoSession).run(setOf(TransferPhase.UPLOAD)) { })
        verify(manager, never()).rescheduleLater()

        // A wait for a socket ends the job and leaves the reschedule to the next connection
        assertEquals(TransferJobOutcome.WAITING, job(true, TransferPassResult.WaitForConnection).run(setOf(TransferPhase.UPLOAD)) { })
        verify(manager).rescheduleLater()
    }

    @Test
    fun `should arm the manager once, and re-arm nothing else, when a pass ends waiting for a socket`() = runTest {
        // Given - an item still uploadable, as it is while the descriptor waits
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))

        // When
        val outcome = job(true, TransferPassResult.WaitForConnection).run(setOf(TransferPhase.UPLOAD)) { }

        // Then - the manager's watchdog wakes on this one call
        assertEquals(TransferJobOutcome.WAITING, outcome)
        verify(manager, times(1)).rescheduleLater()
        verify(manager, never()).afterPreparation()
    }

    @Test
    fun `should hand what a preparation prepared to the upload once its pass ends`() = runTest {
        // When - PrepareService's pass, done or backing off
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.PREPARE)) { }
        job(true, TransferPassResult.Retry(5_000)).run(setOf(TransferPhase.PREPARE)) { }

        // Then
        verify(manager, times(2)).afterPreparation()
    }

    @Test
    fun `should hand nothing over after an upload pass, a stopped preparation or one with no session`() = runTest {
        // When
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.UPLOAD)) { }
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.PREPARE, TransferPhase.UPLOAD)) { }
        job(true, TransferPassResult.Stopped).run(setOf(TransferPhase.PREPARE)) { }
        job(true, TransferPassResult.NoSession).run(setOf(TransferPhase.PREPARE)) { }

        // Then - the upload pass sends what it uploads itself; a lock or a logout reschedules after the PIN
        verify(manager, never()).afterPreparation()
    }

    @Test
    fun `should arm the next connection when an upload pass ends done with an item still uploadable`() = runTest {
        // Given
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))

        // When
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.UPLOAD)) { }

        // Then - nothing else re-arms it, so it would sit until a new send
        verify(manager).rescheduleLater()
    }

    @Test
    fun `should not arm anything when a done pass leaves only a descriptor to send`() = runTest {
        // Given - every item uploaded, the message waiting for its recipient's session
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true, itemsLeft = false))

        // When
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.UPLOAD)) { }

        // Then - each pass would find the same, and the session's arrival sends it
        verify(manager, never()).rescheduleLater()
        verify(manager, never()).rescheduleOnNextEvent()
    }

    @Test
    fun `should arm the next connection only, not the watchdog, when a pass that threw leaves an item uploadable`() = runTest {
        // Given
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))

        // When
        val outcome = throwingJob().run(setOf(TransferPhase.UPLOAD)) { }

        // Then - the platform runs a RETRY again after its back-off
        assertEquals(TransferJobOutcome.RETRY, outcome)
        verify(manager).rescheduleOnNextEvent()
        verify(manager, never()).rescheduleLater()
    }

    @Test
    fun `should arm the next connection only, not the watchdog, when an upload pass ends in a retry with an item uploadable`() = runTest {
        // Given
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))

        // When
        val outcome = job(true, TransferPassResult.Retry(30_000)).run(setOf(TransferPhase.UPLOAD)) { }

        // Then
        assertEquals(TransferJobOutcome.RETRY, outcome)
        verify(manager).rescheduleOnNextEvent()
        verify(manager, never()).rescheduleLater()
    }

    @Test
    fun `should not arm anything when nothing is uploadable or the pass has no upload`() = runTest {
        // Given
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = false), null)

        // When
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.UPLOAD)) { }
        job(true, TransferPassResult.Retry(0)).run(setOf(TransferPhase.UPLOAD)) { }
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))
        job(true, TransferPassResult.Done).run(setOf(TransferPhase.DOWNLOAD)) { }

        // Then
        verify(manager, never()).rescheduleLater()
        verify(manager, never()).rescheduleOnNextEvent()
    }

    @Test
    fun `should withdraw the announced preparation when the session is unusable`() = runTest {
        // When
        job(usable = false).run(setOf(TransferPhase.PREPARE)) { }

        // Then - the counter an upload pass waits on does not leak
        verify(runner, times(1)).preparationNotStarted()
    }

    @Test
    fun `should leave the announcement to PrepareService when the foreground start is refused, and withdraw none for an upload-only job`() = runTest {
        // When
        job(usable = false).run(setOf(TransferPhase.UPLOAD)) { }
        job(usable = true).run(setOf(TransferPhase.PREPARE)) { throw IllegalStateException("refused") }

        // Then
        verify(runner, never()).preparationNotStarted()
    }

    @Test
    fun `should not arm anything after a stopped or session-less pass even with an item uploadable`() = runTest {
        // Given
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))

        // When
        job(true, TransferPassResult.Stopped).run(setOf(TransferPhase.UPLOAD)) { }
        job(true, TransferPassResult.NoSession).run(setOf(TransferPhase.UPLOAD)) { }

        // Then
        verify(manager, never()).rescheduleLater()
        verify(manager, never()).rescheduleOnNextEvent()
    }

    @Test
    fun `should not arm anything when the session ended between the pass and the check for what is left`() = runTest {
        // Given - usable for the job's start, locked once the pass is over
        whenever(store.unfinished()).thenReturn(unfinished(uploadable = true))
        var checks = 0
        runner.stub { onBlocking { run(any(), anyOrNull(), any()) } doReturn TransferPassResult.Done }
        val job = TransferJob(session = { ++checks == 1 }, runner = dagger.Lazy { runner }, manager = dagger.Lazy { manager }, store = dagger.Lazy { store })

        // When
        job.run(setOf(TransferPhase.UPLOAD)) { }

        // Then - `stopForLock` already ran; a re-armed `waiting` would outlive it
        verify(manager, never()).rescheduleLater()
        verify(manager, never()).rescheduleOnNextEvent()
    }
}
