package com.nyx.nyxchat.desktop.call

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.desktop.window.SharingBar
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.LocalCallDeviceSelector
import com.nyx.nyxchat.ui.call.LocalScreenShare
import com.nyx.nyxchat.ui.call.MediaDevice
import com.nyx.nyxchat.ui.call.ScreenPicker
import com.nyx.nyxchat.ui.call.ScreenShareHost
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import com.nyx.nyxchat.ui.platform.FrameView
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.window.WindowModals
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ScreenShareUiTest {

    private val screen = ScreenTarget("s1", "Display 1", isScreen = true)
    private val window = ScreenTarget("w1", "Notes", isScreen = false)

    @Test
    fun `the picker offers the first screen, and Share hands over the chosen tile`() = runComposeUiTest {
        val picked = mutableListOf<String>()
        setContent { MyApplicationTheme { WindowModals { ScreenPicker(ScreenSources.Found(listOf(screen), listOf(window)), { picked += it.id }, {}, {}) } } }
        waitForIdle()

        onNodeWithText("Choose what to share").assertIsDisplayed()
        onNodeWithText("Display 1").assertIsSelected()
        onNodeWithText("Share").performClick()
        onNodeWithText("Notes").performClick()
        waitForIdle()
        assertEquals(listOf("s1"), picked)

        onNodeWithText("Share").performClick()

        assertEquals(listOf("s1", "w1"), picked)
    }

    @Test
    fun `the bar of a share says so and stops it`() = runComposeUiTest {
        var stopped = 0
        setContent { MyApplicationTheme { SharingBar { stopped++ } } }
        waitForIdle()

        onNodeWithText("You are sharing your screen").assertIsDisplayed()
        onNodeWithText("Stop").performClick()

        assertEquals(1, stopped)
    }

    @Test
    fun `a screen recording permission that was refused shows the notice, and its button opens the settings`() = runComposeUiTest {
        var opened = 0
        var picked = false
        setContent { MyApplicationTheme { ScreenPicker(ScreenSources.PermissionDenied, { picked = true }, { opened++ }, {}) } }
        waitForIdle()

        onNodeWithText("Screen recording is off").assertIsDisplayed()
        onNodeWithText("Open settings").performClick()

        assertEquals(1, opened)
        assertEquals(false, picked)
    }

    @Test
    fun `an empty list says there is nothing to share`() = runComposeUiTest {
        setContent { MyApplicationTheme { ScreenPicker(ScreenSources.Found(emptyList(), emptyList()), {}, {}, {}) } }
        waitForIdle()

        onNodeWithText("There is nothing to share").assertIsDisplayed()
    }

    @Test
    fun `the group call screen shows the screen of the sharer large, apart from the cameras`() = runComposeUiTest {
        val video = RecordingVideo()
        setContent { GroupScreen(state(sharer = "pid-bob"), video) }
        waitForIdle()

        onNodeWithContentDescription("Screen of Bob").assertIsDisplayed()
        assertEquals(listOf("pid-bob"), video.screens)
        assertTrue("pid-bob" in video.cameras)
    }

    @Test
    fun `the group call screen draws no screen tile while nobody shares`() = runComposeUiTest {
        val video = RecordingVideo()
        setContent { GroupScreen(state(sharer = null), video) }
        waitForIdle()

        assertTrue(video.screens.isEmpty())
    }

    @Test
    fun `while the app is locked the group call names nobody, draws nobody and can be hung up`() = runComposeUiTest {
        val video = RecordingVideo()
        setContent { GroupScreen(state(sharer = "pid-bob"), video, locked = true) }
        waitForIdle()

        onNodeWithText("Nyx").assertIsDisplayed()
        onNodeWithText("Bob", substring = true).assertDoesNotExist()
        assertTrue(video.screens.isEmpty() && video.cameras.isEmpty())
        onNodeWithContentDescription("Hang up").assertIsDisplayed()
    }

    private fun state(sharer: String?) = GroupCallState(
        phase = GroupCallPhase.ACTIVE,
        callId = "call-1",
        groupId = "g1",
        participants = listOf(GroupCallParticipant("pid-bob", "did:peer:2.bob", "Bob", null, muted = false, camera = true, speaking = false, proven = true)),
        screenSharer = sharer,
    )

    @androidx.compose.runtime.Composable
    private fun GroupScreen(state: GroupCallState, video: GroupCallVideo, locked: Boolean = false) {
        val controller = mock<GroupCallController>()
        whenever(controller.state).thenReturn(MutableStateFlow(state))
        whenever(controller.video).thenReturn(video)
        val auth = mock<AuthenticationStateManager>()
        whenever(auth.isLocked).thenReturn(MutableStateFlow(locked))
        val pictures = mock<ProfilePictureRepository>()
        whenever(pictures.observeOwn()).thenReturn(MutableStateFlow(null))
        val viewModel = GroupCallViewModel({ controller }, PaywallRequests(), auth, pictures)
        androidx.compose.runtime.CompositionLocalProvider(
            LocalCallDeviceSelector provides NoDevices,
            LocalScreenShare provides NoScreens,
        ) {
            MyApplicationTheme { GroupCallRoot(viewModel, join = null, onClose = {}) }
        }
    }

    private class RecordingVideo : GroupCallVideo {
        val cameras = mutableListOf<String?>()
        val screens = mutableListOf<String>()

        override fun createView(context: PlatformContext, pid: String?): PlatformView = FrameView(mirrored = pid == null).also { cameras += pid }

        override fun createScreenView(context: PlatformContext, pid: String): PlatformView = FrameView(mirrored = false, whole = true).also { screens += pid }

        override fun release(view: PlatformView) = Unit
    }

    private object NoDevices : CallDeviceSelector {
        override fun devices(kind: DeviceKind): List<MediaDevice> = emptyList()

        override fun selected(kind: DeviceKind): String? = null

        override fun select(kind: DeviceKind, id: String) = Unit
    }

    private object NoScreens : ScreenShareHost {
        override fun sources(): ScreenSources = ScreenSources.Failed

        override fun openPermissionSettings() = Unit

        override suspend fun prepare(target: ScreenTarget) = Unit
    }
}
