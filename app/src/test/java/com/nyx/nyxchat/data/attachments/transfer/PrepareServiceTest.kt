package com.nyx.nyxchat.data.attachments.transfer

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [PrepareService]'s foreground type (`docs/protocols/attachments.md`, "On the device"): a video's transcode runs
 * under it on API 34+, as `mediaProcessing` from API 35, where that type exists, and as `dataSync`
 * on API 34. The manifest declares both ([com.nyx.nyxchat.MergedManifestTest]); below API 34 the
 * preparation runs in the WorkManager foreground worker instead.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PrepareServiceTest {

    @Test
    fun `should stop by the id of its last start once its passes end, so that a start on its way is not cut off`() {
        val job = mock<TransferJob> { onBlocking { run(any(), any()) } doReturn TransferJobOutcome.DONE }
        val texts = mock<TransferNotifications> { on { preparing() } doReturn Notification() }
        val service = Robolectric.buildService(PrepareService::class.java).get().apply {
            transferJob = dagger.Lazy { job }
            notifications = dagger.Lazy { texts }
        }

        service.onStartCommand(null, 0, 1)
        service.onStartCommand(null, 0, 2)

        val deadline = System.currentTimeMillis() + 5_000
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(2, shadowOf(service).stopSelfId)
    }

    @Test
    fun `should not stop a service it has asked to start and that has not gone foreground yet`() {
        val stopped = mutableListOf<Intent>()
        val context: Context = mock {
            on { startForegroundService(anyOrNull()) } doReturn mock<ComponentName>()
            on { stopService(any()) } doAnswer { stopped.add(it.getArgument(0)) }
        }

        // The lock comes between the start and its answer
        PrepareService.start(context)
        PrepareService.stop(context)

        assertTrue("stopping it now would end the app", stopped.isEmpty())
        assertTrue("the answer is the one that stops it", PrepareService.starts.answered())

        // With nothing unanswered a stop goes at once
        PrepareService.stop(context)
        assertEquals(1, stopped.size)
    }

    @Test
    fun `should start as mediaProcessing from API 35 and as dataSync on API 34`() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, PrepareService.foregroundType(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, PrepareService.foregroundType(Build.VERSION_CODES.VANILLA_ICE_CREAM))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, PrepareService.foregroundType(Build.VERSION_CODES.BAKLAVA))
    }

    @Test
    fun `should run a pass that ended wanting another try again itself, until the runner gives the item up`() = runTest {
        // A pick the provider cannot read: two passes end wanting another try, and the third finds the item failed for good
        val answers = ArrayDeque(listOf(TransferJobOutcome.RETRY, TransferJobOutcome.RETRY, TransferJobOutcome.DONE))
        var passes = 0

        val outcome = runPreparePasses {
            passes++
            answers.removeFirst()
        }

        assertEquals(TransferJobOutcome.DONE, outcome)
        assertEquals(3, passes)
        assertEquals(2 * PREPARE_RERUN_DELAY_MILLIS, currentTime)
    }

    @Test
    fun `should stop rerunning after the passes the runner counts as a stall, and leave the last one wanting a try`() = runTest {
        var passes = 0

        val outcome = runPreparePasses {
            passes++
            TransferJobOutcome.RETRY
        }

        assertEquals(TransferJobOutcome.RETRY, outcome)
        assertEquals(TransferRunner.MAX_STALLED_PASSES, passes)
    }

    @Test
    fun `should run a pass that did not end wanting a try once`() = runTest {
        listOf(TransferJobOutcome.DONE, TransferJobOutcome.NO_SESSION, TransferJobOutcome.STOPPED, TransferJobOutcome.WAITING).forEach { ended ->
            var passes = 0

            val outcome = runPreparePasses {
                passes++
                ended
            }

            assertEquals(ended, outcome)
            assertEquals(ended.name, 1, passes)
        }
    }

    @Test
    fun `should run no more passes once the service is stopped while it waits to rerun`() = runTest {
        var passes = 0
        val running = launch {
            runPreparePasses {
                passes++
                TransferJobOutcome.RETRY
            }
        }
        runCurrent()
        assertEquals(1, passes)

        running.cancel()
        advanceTimeBy(10 * PREPARE_RERUN_DELAY_MILLIS)
        runCurrent()

        assertEquals(1, passes)
    }
}
