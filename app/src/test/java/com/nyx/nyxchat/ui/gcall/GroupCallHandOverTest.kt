package com.nyx.nyxchat.ui.gcall

import android.Manifest
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.call.CallRoot
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An answered ring that goes on from the 1:1 call's window into the group call's. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupCallHandOverTest {
    private val hangUp = RuntimeEnvironment.getApplication().getString(R.string.call_hang_up)
    private val ring = MutableStateFlow(CallState(CallPhase.FETCHING))
    private val events = mutableListOf<CallEvent>()
    private val calls: CallController = mock {
        on { state } doReturn ring
        on { controls } doReturn MutableStateFlow(CallControls())
        val pictures: CallVideo = mock {
            on { remoteVideoLive } doReturn MutableStateFlow(false)
            on { localVideo } doReturn MutableStateFlow(false)
        }
        on { video } doReturn pictures
        onBlocking { handle(any()) } doAnswer { events.add(it.getArgument(0)) }
    }
    private val call = MutableStateFlow(GroupCallState())
    private var closed = false

    private fun ringWindow(): ComposeSemanticsHost {
        val viewModel = CallViewModel({ calls }, mock())
        return ComposeSemanticsHost { MyApplicationTheme { CallRoot(viewModel, onClose = { closed = true }) } }
    }

    private fun groupWindow(controller: GroupCallController): ComposeSemanticsHost {
        val viewModel = GroupCallViewModel({ controller }, mock(), mock { on { isLocked } doReturn MutableStateFlow(false) }, mock())
        return ComposeSemanticsHost { MyApplicationTheme { GroupCallRoot(viewModel, GroupCallJoin("call", GroupCallOrigin.RING, confirmed = true), onClose = { closed = true }) } }
    }

    /** Everything with a text or a description, and where it is. */
    private fun ComposeSemanticsHost.picture(): List<Pair<String, Rect>> = unmergedNodes().mapNotNull { node ->
        val label = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        label?.let { it to node.boundsInRoot }
    }

    @Test
    fun `both windows show the same at the same places until the call is up`() {
        val before = ringWindow().use { it.picture() }
        assertTrue(before.map { it.first }.containsAll(listOf("Connecting…", hangUp)))

        for (phase in listOf(GroupCallPhase.IDLE, GroupCallPhase.JOINING)) {
            call.value = GroupCallState(phase, callId = "call", groupId = "group")
            groupWindow(
                mock {
                    on { state } doReturn call
                    onBlocking { callOf(any()) } doSuspendableAnswer { awaitCancellation() }
                },
            ).use { assertEquals("$phase", before, it.picture()) }
        }
    }

    @Test
    fun `the ring's window stays until the group call's covers it, and hangs up meanwhile`() {
        ringWindow().use { window ->
            ring.value = CallState(CallPhase.IDLE, handOver = GroupHandOver("call"))
            window.settle()
            assertFalse(closed)

            window.click(window.nodeWithContentDescription(hangUp))
            assertEquals(listOf<CallEvent>(CallEvent.HangUp), events)

            ring.value = CallState(CallPhase.IDLE, handOver = GroupHandOver("call", hungUp = true))
            window.settle()
            assertTrue(closed)
        }
    }

    @Test
    fun `a window that nothing covers closes by itself`() {
        ring.value = CallState(CallPhase.IDLE, handOver = GroupHandOver("call"))
        ringWindow().use { window ->
            window.advanceTimeBy(3_000)
            assertTrue(closed)
        }
    }

    @Test
    fun `a hang-up before the join is through takes the join back`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val found = CompletableDeferred<Unit>()
        var joined = false
        val controller: GroupCallController = mock {
            on { state } doReturn call
            onBlocking { worksHere() } doReturn true
            onBlocking { callOf(any()) } doReturn GroupCall("call", "group", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), 0, 0, null, ownStart = false, joinedAtMs = null)
            onBlocking { needsWarning(any()) } doReturn false
            onBlocking { join(any(), any()) } doSuspendableAnswer {
                found.await()
                joined = true
                null
            }
        }
        groupWindow(controller).use { window ->
            window.click(window.nodeWithContentDescription(hangUp))
            found.complete(Unit)
            window.settle()

            assertTrue(closed)
            assertFalse(joined)
        }
    }
}
