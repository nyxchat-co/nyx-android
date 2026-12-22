package com.nyx.nyxchat.data.attachments.transfer

import android.app.Notification
import android.app.job.JobParameters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [UserTransferJobService] and its [JobRuns] (`docs/protocols/attachments.md`, "On the device"): the upload job and the
 * download job can run at once on one service, and a stop names one of them by its id, so only that
 * job's run is cancelled; the other goes on and ends its job itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class UserTransferJobServiceTest {

    private companion object {
        const val UPLOAD = PlatformTransferScheduler.UPLOAD_JOB_ID
        const val DOWNLOAD = PlatformTransferScheduler.DOWNLOAD_JOB_ID
        const val WAIT_SECONDS = 5L
    }

    // the runs

    @Test
    fun `should cancel only the run of the job id that is stopped`() = runTest {
        // Given - both directions running
        val runs = JobRuns(backgroundScope)
        val cancelled = mutableListOf<Int>()
        val downloadDone = CompletableDeferred<Unit>()
        runs.start(UPLOAD) {
            try {
                awaitCancellation()
            } finally {
                cancelled += UPLOAD
            }
        }
        runs.start(DOWNLOAD) {
            try {
                downloadDone.await()
            } finally {
                if (!downloadDone.isCompleted) cancelled += DOWNLOAD
            }
        }
        runCurrent()

        // When - the platform stops the upload
        runs.stop(UPLOAD)
        runCurrent()

        // Then
        assertEquals(listOf(UPLOAD), cancelled)
        assertFalse(runs.isRunning(UPLOAD))
        assertTrue("the download goes on", runs.isRunning(DOWNLOAD))

        // When - the download ends on its own
        downloadDone.complete(Unit)
        runCurrent()

        // Then - it leaves the runs by itself
        assertEquals(listOf(UPLOAD), cancelled)
        assertFalse(runs.isRunning(DOWNLOAD))
    }

    @Test
    fun `should cancel both runs when both jobs are stopped, whichever started last`() = runTest {
        // Given
        val runs = JobRuns(backgroundScope)
        val cancelled = mutableSetOf<Int>()
        listOf(UPLOAD, DOWNLOAD).forEach { id ->
            runs.start(id) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled += id
                }
            }
        }
        runCurrent()

        // When - the network goes: the platform stops each
        runs.stop(UPLOAD)
        runs.stop(DOWNLOAD)
        runCurrent()

        // Then
        assertEquals(setOf(UPLOAD, DOWNLOAD), cancelled)
    }

    @Test
    fun `should leave a run alone when another id with no run is stopped`() = runTest {
        // Given
        val runs = JobRuns(backgroundScope)
        runs.start(DOWNLOAD) { awaitCancellation() }
        runCurrent()

        // When
        runs.stop(UPLOAD)
        runCurrent()

        // Then
        assertTrue(runs.isRunning(DOWNLOAD))
    }

    @Test
    fun `should cancel a run its id still had when that id starts again`() = runTest {
        // Given
        val runs = JobRuns(backgroundScope)
        var firstCancelled = false
        runs.start(UPLOAD) {
            try {
                awaitCancellation()
            } finally {
                firstCancelled = true
            }
        }
        runCurrent()

        // When
        runs.start(UPLOAD) { awaitCancellation() }
        runCurrent()

        // Then - the new run is the id's run, and the old one's end does not take it out
        assertTrue(firstCancelled)
        assertTrue(runs.isRunning(UPLOAD))
    }

    // the service

    @Test
    @Config(sdk = [35])
    fun `should keep the download running when the platform stops the upload that started first`() {
        // Given - the upload job running, then a tapped download
        val started = CountDownLatch(2)
        val cancelled = ConcurrentHashMap.newKeySet<TransferPhase>()
        val transferJob: TransferJob = mock {
            onBlocking { run(any(), any()) } doSuspendableAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                val phase = (invocation.arguments[0] as Set<TransferPhase>).single()
                started.countDown()
                try {
                    awaitCancellation()
                } finally {
                    cancelled += phase
                }
            }
        }
        val service = service(transferJob)
        assertTrue(service.onStartJob(params(UPLOAD)))
        assertTrue(service.onStartJob(params(DOWNLOAD)))
        assertTrue("both runs started", started.await(WAIT_SECONDS, TimeUnit.SECONDS))

        // When
        service.onStopJob(params(UPLOAD))

        // Then - the upload's run is cancelled, and the download's goes on
        awaitUntil { TransferPhase.UPLOAD in cancelled }
        assertEquals(setOf(TransferPhase.UPLOAD), cancelled)

        // When - the download is stopped too
        service.onStopJob(params(DOWNLOAD))

        // Then
        awaitUntil { TransferPhase.DOWNLOAD in cancelled }
        service.onDestroy()
    }

    @Test
    @Config(sdk = [35])
    fun `should end each job with the outcome of its own run`() {
        // Given - the download ends asking for a retry while the upload still runs
        val uploadRunning = CountDownLatch(1)
        val transferJob: TransferJob = mock {
            onBlocking { run(any(), any()) } doSuspendableAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                when ((invocation.arguments[0] as Set<TransferPhase>).single()) {
                    TransferPhase.UPLOAD -> {
                        uploadRunning.countDown()
                        awaitCancellation()
                    }
                    else -> TransferJobOutcome.RETRY
                }
            }
        }
        val service = service(transferJob)
        service.onStartJob(params(UPLOAD))
        assertTrue(uploadRunning.await(WAIT_SECONDS, TimeUnit.SECONDS))

        // When
        service.onStartJob(params(DOWNLOAD))

        // Then - the download's job ended, with the back-off it asked for
        val shadow = org.robolectric.Shadows.shadowOf(service)
        awaitUntil { shadow.isJobFinished }
        assertTrue(shadow.isRescheduleNeeded)
        service.onDestroy()
    }

    private fun service(transferJob: TransferJob): UserTransferJobService {
        val notifications: TransferNotifications = mock {
            on { sending() } doReturn Notification()
            on { downloading() } doReturn Notification()
        }
        return UserTransferJobService().apply {
            this.transferJob = dagger.Lazy { transferJob }
            this.notifications = dagger.Lazy { notifications }
        }
    }

    private fun params(jobId: Int): JobParameters = mock { on { this.jobId } doReturn jobId }

    /** The runs go on the default dispatcher: waits, briefly, for [condition]. */
    private fun awaitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!condition()) {
            assertTrue("timed out", System.nanoTime() < deadline)
            Thread.sleep(10)
        }
    }
}
