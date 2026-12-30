package com.nyx.nyxchat.desktop.call

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.desktop.shell.TwoPaneShell
import com.nyx.nyxchat.di.LocalViewModelFactory
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.VideoSlot
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.CallPlace
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.LocalCallDeviceSelector
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.call.LocalScreenShare
import com.nyx.nyxchat.ui.call.MediaDevice
import com.nyx.nyxchat.ui.call.ScreenShareHost
import com.nyx.nyxchat.ui.call.callPane
import com.nyx.nyxchat.ui.platform.FrameView
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.WindowModals
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The calls of the window over a stand-in for its two panes. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class WindowCallTest {
    private val controller = FakeCalls()
    private val groupCalls = mock<GroupCallController> { on { state } doReturn MutableStateFlow(GroupCallState()) }
    private val devices = FakeDevices()
    private val place = CallPlace()

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    @Test
    fun `a ring is a dialog that names the caller and declines`() = windowTest(state(CallPhase.RINGING, direction = CallDirection.INCOMING, connected = false)) {
        onNodeWithText("Daniel").assertIsDisplayed()
        onNodeWithText("is calling you").assertIsDisplayed()
        onNodeWithText("Answer").assertIsDisplayed()

        onNodeWithText("Decline").performClick()

        assertEquals(listOf<CallEvent>(CallEvent.Decline), controller.events)
    }

    @Test
    fun `a running call lies over the open chat and leaves the list in reach`() = windowTest(state(CallPhase.ACTIVE)) {
        onNodeWithText("Daniel").assertIsDisplayed()
        onNodeWithText("The list").assertIsDisplayed()
        onNodeWithText("Nothing open").assertDoesNotExist()

        onNodeWithContentDescription("Hang up").performClick()

        assertEquals(listOf<CallEvent>(CallEvent.HangUp), controller.events)
    }

    @Test
    fun `opening a chat leaves the call as a bar that leads back, and the picture stops meanwhile`() = windowTest(state(CallPhase.ACTIVE)) {
        assertTrue(controller.picture.visible)

        onNodeWithText("The list").performClick()
        waitForIdle()

        onNodeWithText("Open chat Amy").assertIsDisplayed()
        onNodeWithContentDescription("Mute").assertIsDisplayed()
        onNodeWithContentDescription("Devices").assertDoesNotExist()
        assertEquals(false, controller.picture.visible)

        onNodeWithText("Daniel").performClick()
        waitForIdle()

        onNodeWithText("Open chat Amy").assertDoesNotExist()
        assertTrue(controller.picture.visible)

        // The chat that was already open under the call
        onNodeWithText("The list").performClick()
        waitForIdle()

        onNodeWithText("Open chat Amy").assertIsDisplayed()
        onNodeWithContentDescription("Devices").assertDoesNotExist()
    }

    @Test
    fun `escape leads from the call to what was there`() = windowTest(state(CallPhase.ACTIVE)) {
        onNodeWithContentDescription("Mute").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        onNodeWithText("Nothing open").assertIsDisplayed()
    }

    @Test
    fun `a narrow window gives the call all of it, with the way back to the chats`() = windowTest(state(CallPhase.ACTIVE), width = 600) {
        onNodeWithText("The list").assertDoesNotExist()
        onNodeWithContentDescription("Fill the window").assertDoesNotExist()

        onNodeWithContentDescription("Back to the chat").performClick()
        waitForIdle()

        onNodeWithText("The list").assertIsDisplayed()
        onNodeWithContentDescription("Hang up").assertIsDisplayed()
    }

    @Test
    fun `the call takes the whole window and gives it back`() = windowTest(state(CallPhase.ACTIVE)) {
        onNodeWithContentDescription("Fill the window").performClick()
        waitForIdle()
        onNodeWithText("The list").assertDoesNotExist()

        onNodeWithContentDescription("Show the chats").performClick()
        waitForIdle()
        onNodeWithText("The list").assertIsDisplayed()
    }

    @Test
    fun `without a signed-in window a call fills it and names nobody`() =
        windowTest(state(CallPhase.CONNECTING, presentation = CallPresentation.GENERIC, connected = false), signedIn = false) {
            onNodeWithText("Nyx").assertIsDisplayed()
            onNodeWithText("Daniel").assertDoesNotExist()
            onNodeWithText("The PIN pad").assertDoesNotExist()
            onNodeWithContentDescription("Fill the window").assertDoesNotExist()
            onNodeWithContentDescription("Back to the chat").assertDoesNotExist()
        }

    @Test
    fun `only a call that is up and named marks the row of its chat`() = windowTest(state(CallPhase.ACTIVE)) {
        assertEquals("amy", place.row?.conversationId)

        // A call of a hidden chat names no chat
        controller.state.value = state(CallPhase.ACTIVE, conversationId = null)
        waitForIdle()
        assertNull(place.row)

        controller.state.value = state(CallPhase.ACTIVE, presentation = CallPresentation.GENERIC)
        waitForIdle()
        assertNull(place.row)
    }

    @Test
    fun `the devices menu marks the one in use and takes another`() = windowTest(state(CallPhase.ACTIVE)) {
        onNodeWithContentDescription("Devices").performClick()
        waitForIdle()
        onNodeWithText("Built-in").assertIsSelected()
        onNodeWithText("Headset").assertIsNotSelected()

        onNodeWithText("Headset").performClick()
        waitForIdle()

        assertEquals(DeviceKind.MICROPHONE to "headset", devices.chosen)
        onNodeWithText("Headset").assertDoesNotExist()
    }

    private fun state(
        phase: CallPhase,
        direction: CallDirection = CallDirection.OUTGOING,
        presentation: CallPresentation = CallPresentation.NAMED,
        conversationId: String? = "amy",
        connected: Boolean = true,
    ) = CallState(
        phase = phase,
        call = CallView(
            callId = callId,
            direction = direction,
            presentation = presentation,
            conversationId = conversationId,
            requestedMedia = CallMedia.AUDIO,
            localMedia = CallMedia.AUDIO,
            remoteMedia = CallMedia.AUDIO,
            cameraEnabled = false,
            remoteRinging = false,
            connectedAtMs = if (connected) elapsedRealtimeMs() - 65_000 else null,
        ),
    )

    private val callId = CallId.random()

    private fun windowTest(first: CallState, width: Int = 1100, signedIn: Boolean = true, body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        controller.state.value = first
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val factory = viewModelFactory { initializer { CallViewModel({ controller }, PaywallRequests()) } }
        var shown by mutableStateOf(true)
        setContent {
            if (!shown) return@setContent
            CompositionLocalProvider(
                LocalViewModelStoreOwner provides owner,
                LocalViewModelFactory provides factory,
                LocalCallPlace provides place,
                LocalCallDeviceSelector provides devices,
                LocalScreenShare provides mock<ScreenShareHost>(),
            ) {
                MyApplicationTheme {
                    WindowModals {
                        Box(Modifier.width(width.dp).height(700.dp)) {
                            CallOverlay(controller, groupCalls) {
                                if (!signedIn) {
                                    Text("The PIN pad")
                                    return@CallOverlay
                                }
                                val paneNavigation = rememberNavController()
                                ShareWindowWithCall(paneNavigation)
                                TwoPaneShell(
                                    list = { open -> Text("The list", Modifier.clickable { open("chat/Amy") }) },
                                    pane = { composable("chat/Amy") { Text("Open chat Amy") } },
                                    paneNavigation = paneNavigation,
                                    nothingOpen = { Text("Nothing open") },
                                    paneFrame = { alone, content -> Box(Modifier.callPane(LocalCallPlace.current, alone)) { content() } },
                                )
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        body()
        shown = false
        waitForIdle()
    }

    private class FakeCalls : CallController {
        override val state = MutableStateFlow(CallState())
        override val controls = MutableStateFlow(CallControls())
        val picture = FakeVideo()
        override val video: CallVideo = picture
        override val available = MutableStateFlow(true)
        val events = mutableListOf<CallEvent>()

        override suspend fun handle(event: CallEvent): Boolean {
            events += event
            return true
        }

        override suspend fun start(conversationId: String, media: CallMedia, warned: Boolean) = false

        override suspend fun needsWarning(conversationId: String) = false

        override suspend fun peerName(conversationId: String) = "Daniel"

        override fun setMuted(muted: Boolean) = Unit

        override fun setRoute(route: CallRoute) = Unit

        override fun onScreenVisible(visible: Boolean) = Unit

        override fun clearMissedCall() = Unit
    }

    private class FakeVideo : CallVideo {
        var visible = false
        override val remoteVideoLive = MutableStateFlow(false)
        override val localVideo = MutableStateFlow(false)

        override fun createView(context: PlatformContext, slot: VideoSlot, whole: Boolean): PlatformView = FrameView(mirrored = false)

        override fun release(view: PlatformView) = Unit

        override fun switchCamera() = Unit

        override fun setScreenVisible(visible: Boolean) {
            this.visible = visible
        }

        override fun setPictureInPicture(inPip: Boolean) = Unit

        override fun setOnHold(held: Boolean) = Unit
    }

    private class FakeDevices : CallDeviceSelector {
        var chosen: Pair<DeviceKind, String>? = null

        override fun devices(kind: DeviceKind) =
            if (kind == DeviceKind.MICROPHONE) listOf(MediaDevice("built-in", "Built-in"), MediaDevice("headset", "Headset")) else emptyList()

        override fun selected(kind: DeviceKind): String? = null

        override fun select(kind: DeviceKind, id: String) {
            chosen = kind to id
        }
    }
}
