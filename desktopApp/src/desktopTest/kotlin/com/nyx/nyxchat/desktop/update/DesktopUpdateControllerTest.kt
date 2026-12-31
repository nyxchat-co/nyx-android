package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.media.VoiceRecorderState
import com.nyx.nyxchat.desktop.testComponent
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveSoftUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val WAIT = 1_000L
private const val HOUR = 60L * 60 * 1000

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopUpdateControllerTest {
    private val soft = MutableStateFlow<SoftUpdate?>(null)
    private val required = MutableStateFlow<UpdateRequired?>(null)
    private val busy = MutableStateFlow(false)
    private val dismissals = object : FlexibleUpdateDismissals {
        var code = 0
        override fun dismissedVersionCode() = code
        override fun dismiss(versionCode: Int) {
            code = versionCode
        }
    }
    private val asked = mutableListOf<Long>()
    private var fetch: suspend (Long, () -> Unit) -> Unit = { _, _ -> }

    private fun TestScope.controller(fetches: Boolean = true, canRestart: Boolean = true) = DesktopUpdateController(
        soft = soft,
        required = required,
        busy = busy,
        dismissals = dismissals,
        fetches = fetches,
        canRestart = canRestart,
        fetch = { announced, onDownload ->
            asked += announced
            fetch(announced, onDownload)
        },
        runningBuild = 100,
        scope = backgroundScope,
        monotonicMs = { testScheduler.currentTime },
        startDelayMs = { WAIT },
    ).also { it.start() }

    private fun available(build: Long) {
        soft.value = SoftUpdate(UpdateLevel.AVAILABLE, build)
    }

    private fun TestScope.after(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun `nothing is asked for until a newer build is announced, and then only after the wait`() = runTest {
        controller()
        after(HOUR)
        assertEquals(emptyList(), asked)

        available(101)
        after(WAIT - 1)
        assertEquals(emptyList(), asked)
        after(1)

        assertEquals(listOf(101L), asked)
    }

    @Test
    fun `a build only the required update names is asked for too`() = runTest {
        controller()

        required.value = UpdateRequired(102)
        after(WAIT)

        assertEquals(listOf(102L), asked)
    }

    @Test
    fun `a build that failed is asked for again six hours later, however often it is announced`() = runTest {
        fetch = { _, _ -> throw IOException("no mediator") }
        controller()

        available(101)
        after(WAIT)
        soft.value = null
        runCurrent()
        available(101)
        after(5 * HOUR)
        assertEquals(1, asked.size)
        after(HOUR)

        assertEquals(2, asked.size)
    }

    @Test
    fun `a build with nothing to fetch with requests nothing`() = runTest {
        controller(fetches = false)

        available(101)
        after(24 * HOUR)

        assertEquals(emptyList(), asked)
    }

    @Test
    fun `dismissal hides this version and a newer one shows again`() = runTest {
        val updates = controller(canRestart = false)
        available(101)
        runCurrent()
        assertEquals(FlexibleUpdate.Available(101), updates.banner.value)

        updates.dismiss()
        runCurrent()

        assertEquals(FlexibleUpdate.None, updates.banner.value)
        assertEquals(101, dismissals.code)

        available(102)
        runCurrent()

        assertEquals(FlexibleUpdate.Available(102), updates.banner.value)
    }

    @Test
    fun `an urgent update cannot be closed, and an earlier dismissal does not hide it`() = runTest {
        dismissals.code = 101
        val updates = controller(canRestart = false)
        soft.value = SoftUpdate(UpdateLevel.URGENT, 101)
        runCurrent()

        assertEquals(FlexibleUpdate.Available(101), updates.banner.value)

        soft.value = SoftUpdate(UpdateLevel.URGENT, 102)
        runCurrent()
        updates.dismiss()
        runCurrent()

        assertTrue(updates.urgent.value)
        assertEquals(FlexibleUpdate.Available(102), updates.banner.value)
        assertEquals(101, dismissals.code)
    }

    @Test
    fun `a required update wins over the banner`() = runTest {
        val updates = controller(canRestart = false)
        soft.value = SoftUpdate(UpdateLevel.URGENT, 101)

        required.value = UpdateRequired(101)
        runCurrent()

        assertEquals(FlexibleUpdate.None, updates.banner.value)
        assertFalse(updates.urgent.value)
    }

    @Test
    fun `the banner says it downloads, offers the restart when done, and hides it during a call`() = runTest {
        val download = CompletableDeferred<Unit>()
        fetch = { _, onDownload ->
            onDownload()
            download.await()
        }
        val updates = controller()
        available(101)
        after(WAIT)
        assertEquals(FlexibleUpdate.Downloading(101), updates.banner.value)

        download.complete(Unit)
        runCurrent()
        assertEquals(FlexibleUpdate.Downloaded(101), updates.banner.value)

        busy.value = true
        runCurrent()
        assertEquals(FlexibleUpdate.None, updates.banner.value)

        busy.value = false
        runCurrent()
        assertEquals(FlexibleUpdate.Downloaded(101), updates.banner.value)
    }

    @Test
    fun `a download that failed leaves the link to the download page`() = runTest {
        fetch = { _, onDownload ->
            onDownload()
            throw IOException("cut")
        }
        val updates = controller()

        available(101)
        after(WAIT)

        assertEquals(FlexibleUpdate.Available(101), updates.banner.value)
    }

    @Test
    fun `while nothing can install it, a finished download keeps the link`() = runTest {
        val updates = controller(canRestart = false)

        available(101)
        after(WAIT)

        assertEquals(listOf(101L), asked)
        assertEquals(FlexibleUpdate.Available(101), updates.banner.value)
    }

    @Test
    fun `the end of the session ends the download that is under way`() = runTest {
        var ended = false
        fetch = { _, _ ->
            try {
                awaitCancellation()
            } finally {
                ended = true
            }
        }
        controller()
        available(101)
        after(WAIT)

        soft.value = null
        runCurrent()

        assertTrue(ended)
    }

    @Test
    fun `a try the end of the session cut is made again as soon as the build is announced again`() = runTest {
        var cut = true
        fetch = { _, _ -> if (cut) awaitCancellation() }
        controller()
        available(101)
        after(WAIT)
        soft.value = null
        runCurrent()
        cut = false

        available(101)
        runCurrent()

        assertEquals(2, asked.size)
    }

    @Test
    fun `the end of a session does not start the wait before the first try over`() = runTest {
        controller()
        available(101)
        after(WAIT - 1)
        soft.value = null
        runCurrent()

        available(101)
        after(1)

        assertEquals(listOf(101L), asked)
    }

    @Test
    fun `a release pins no update key, so an announced build is never fetched`() = runTest {
        val downloader = mock<UpdateDownloader>()
        val softUpdate = mock<ObserveSoftUpdateUseCase> { on { invoke() }.thenReturn(MutableStateFlow(SoftUpdate(UpdateLevel.URGENT, Long.MAX_VALUE))) }
        val updateRequired = mock<ObserveUpdateRequiredUseCase> { on { invoke() }.thenReturn(required) }
        val calls = mock<CallController> { on { state }.thenReturn(MutableStateFlow(CallState())) }
        val groupCalls = mock<GroupCallController> { on { state }.thenReturn(MutableStateFlow(GroupCallState())) }
        val recorder = mock<VoiceRecorder> { on { state }.thenReturn(MutableStateFlow<VoiceRecorderState>(VoiceRecorderState.Idle)) }
        val updates = DesktopUpdateController(softUpdate, updateRequired, calls, groupCalls, recorder, dismissals, UpdateTrustAnchors(), downloader, backgroundScope)

        updates.start()
        after(24 * HOUR)

        verifyNoInteractions(downloader)
    }

    @Test
    fun `the controller builds and starts with the PIN gate closed and reads no key`() {
        val directory = Files.createTempDirectory("nyx-updates").toFile()
        try {
            val component = testComponent(directory)

            component.desktopUpdates.start()

            assertEquals(FlexibleUpdate.None, component.desktopUpdates.banner.value)
            KeyGate.Site.entries.forEach { assertEquals(0, component.keyGate.checkCount(it), it.name) }
        } finally {
            directory.deleteRecursively()
        }
    }
}
