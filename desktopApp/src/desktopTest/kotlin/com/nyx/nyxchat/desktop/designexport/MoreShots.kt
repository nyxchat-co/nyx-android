@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.desktop.shell.MainWindow
import com.nyx.nyxchat.desktop.shell.openInPane
import com.nyx.nyxchat.desktop.window.SharingBar
import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.domain.call.VideoSlot
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.ui.platform.FrameView
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.CallIpSheet
import com.nyx.nyxchat.ui.call.CallPlace
import com.nyx.nyxchat.ui.call.CallRoot
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.call.LocalCallDeviceSelector
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.call.MediaDevice
import com.nyx.nyxchat.ui.call.ScreenPicker
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.desktop.call.CallOverlay
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.domain.call.CallManager
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.gcall.GroupCallControls
import com.nyx.nyxchat.domain.gcall.GroupCallManager
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.websocket.usecase.ObserveClockFaultUseCase
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.components.RecordingStrip
import com.nyx.nyxchat.ui.chat.components.RecordingUi
import com.nyx.nyxchat.ui.chats.ChatsScreen
import com.nyx.nyxchat.ui.update.ClockFaultStrip
import com.nyx.nyxchat.ui.update.ClockFaultViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

private fun <T> force(target: Any, field: String, value: T) {
    val member = target.javaClass.getDeclaredField(field).also { it.isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    (member.get(target) as MutableStateFlow<T>).value = value
}

private fun view(direction: CallDirection, media: CallMedia, connected: Boolean) = CallView(
    callId = CallId.random(),
    direction = direction,
    presentation = CallPresentation.NAMED,
    conversationId = Fake.alexChat,
    requestedMedia = media,
    localMedia = media,
    remoteMedia = media,
    cameraEnabled = media == CallMedia.VIDEO,
    remoteRinging = false,
    connectedAtMs = if (connected) System.nanoTime() / 1_000_000 - 252_000 else null,
)

private fun participant(name: String, muted: Boolean, camera: Boolean, speaking: Boolean) =
    GroupCallParticipant("p-${name.lowercase()}", "did:example:${name.lowercase()}", name, null, muted, camera, speaking, true)

/** The in-call screens, driven by putting a state into the managers the call controllers wrap. */
internal fun callShots(component: DesktopComponent) = if (PHONE) phoneCallShots(component) else windowCallShots(component)

private fun DesktopComponent.ring(value: CallState) = force(findDependency(calls, CallManager::class.java)!!, "mutableState", value)

private fun phoneCallShots(component: DesktopComponent) {
    fun call(screen: String, state: String, description: String, value: CallState) {
        capture(Shot("calls", screen, state, "com.nyx.nyxchat.ui.call.CallRoot", description), act = { component.ring(value) }) { mode ->
            Stage(component, mode) { PhoneCall() }
        }
        component.ring(CallState())
    }
    call("incoming-call", "voice", "A call ringing: answer or decline.", CallState(phase = CallPhase.RINGING, call = view(CallDirection.INCOMING, CallMedia.AUDIO, false)))
    call("active-call", "voice", "A running voice call: caller, timer, mute, speaker, hang up.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.AUDIO, true)))
    call("active-call", "video", "A running video call: the remote picture, the own camera preview and the call controls.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.VIDEO, true)))
    call("active-call", "screen-sharing", "A running call while this phone shares its screen.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.VIDEO, true).copy(screenSharing = true)))
}

private fun windowCallShots(component: DesktopComponent) {
    var place = CallPlace()
    fun picture(on: Boolean) {
        force(component.calls.video, "remoteLive", on)
        force(component.calls.video, "localOn", on)
    }
    fun shot(
        screen: String,
        state: String,
        description: String,
        value: CallState,
        open: String = Fake.alexChat,
        widthDp: Int = 1180,
        video: Boolean = false,
        over: @Composable () -> Unit = {},
        act: SkikoComposeUiTest.() -> Unit = {},
    ) {
        capture(
            Shot("calls", screen, state, "com.nyx.nyxchat.ui.call.WindowCall", description),
            widthDp = widthDp,
            beforeTheme = {
                place = CallPlace()
                component.ring(CallState())
                picture(false)
            },
            act = {
                component.ring(value)
                picture(video)
                settle(2)
                if (video) component.sampleFrames()
                act()
            },
        ) { mode -> CallWindow(component, mode, place, open, over) }
        component.ring(CallState())
        picture(false)
    }

    fun ringing(media: CallMedia) = CallState(phase = CallPhase.RINGING, call = view(CallDirection.INCOMING, media, false))
    fun active(media: CallMedia = CallMedia.AUDIO) = CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, media, true))

    shot("incoming-call", "voice", "A ring: a dialog over the blurred window.", ringing(CallMedia.AUDIO))
    shot("incoming-call", "video", "A video ring, which can also be answered without video.", ringing(CallMedia.VIDEO))
    shot("outgoing-call", "calling", "A call being placed.", CallState(phase = CallPhase.OFFERED, call = view(CallDirection.OUTGOING, CallMedia.AUDIO, false)))
    shot("active-call", "voice", "A voice call in the pane beside the chat list, whose row says so.", active())
    shot("active-call", "video", "A video call in the pane.", active(CallMedia.VIDEO), video = true)
    shot("active-call", "filled", "The call over the whole window.", active(), act = { place.filled = true })
    shot("active-call", "small-window", "A narrow window, which the call fills, with the way back to the chats.", active(), widthDp = 560)
    shot("active-call", "devices", "The menu of microphones, speakers and cameras over its button.", active(), act = {
        onNodeWithContentDescription("Devices").performClick()
    })
    shot("active-call", "elsewhere", "Another chat is open, so the call is a bar.", active(), open = Fake.teamChat, act = { place.aside = true })
    shot("active-call", "share-picker", "Choosing what to share.", active(), over = {
        ScreenPicker(
            ScreenSources.Found(
                listOf(ScreenTarget("s1", "Built-in display", true), ScreenTarget("s2", "External display", true)),
                listOf("Notes", "Meeting agenda - Pages", "Terminal", "Photos").mapIndexed { index, title -> ScreenTarget("w$index", title, false) },
            ),
            {},
            {},
            {},
        )
    })
    shot("address-question", "default", "What a call that leaves Tor shows, asked before it.", CallState(), over = {
        CallIpSheet(stringResource(R.string.call_ip_anyway), {}, {})
    })
    val groupCalls = findDependency(component.groupCalls, GroupCallRepository::class.java)!!
    val start = GroupCallStart(Fake.teamChat, "export-group-call", ByteArray(32), GroupCallMedia.AUDIO)
    runBlocking { groupCalls.record(start, "did:example:sam", System.currentTimeMillis(), System.currentTimeMillis(), ownStart = false) }
    capture(Shot("calls", "group-call-strip", "default", "com.nyx.nyxchat.ui.window.WindowGroupStrip", "A group with a call on, which is joined on the phone."), widthDp = 1180) { mode ->
        ShellStage(component, mode, Destinations.chatRoute(Fake.teamChat))
    }
    runBlocking { groupCalls.end(start.callId, System.currentTimeMillis()) }
    capture(Shot("calls", "sharing-bar", "default", "com.nyx.nyxchat.desktop.window.SharingBar", "What stays on the screen while the window is hidden for a share."), heightDp = 72, widthDp = 340) { mode ->
        Stage(component, mode) { SharingBar {} }
    }
}

/** A plain picture in each video view, since no call carries one here. */
private fun DesktopComponent.sampleFrames() {
    val views = calls.video.javaClass.getDeclaredField("views").apply { isAccessible = true }.get(calls.video) as Map<*, *>
    for ((slot, view) in views) {
        val own = slot == VideoSlot.LOCAL
        val rgba = ByteArray(FRAME_WIDTH * FRAME_HEIGHT * 4) { index ->
            val row = index / 4 / FRAME_WIDTH
            when (index % 4) {
                0 -> (if (own) 68 else 96) - row / 8
                1 -> (if (own) 82 else 114) - row / 8
                2 -> (if (own) 116 else 126) - row / 8
                else -> 255
            }.toByte()
        }
        (view as FrameView).show(FRAME_WIDTH, FRAME_HEIGHT, 0, rgba)
    }
}

private const val FRAME_WIDTH = 640
private const val FRAME_HEIGHT = 360

/** The signed-in window with its calls over it, stacked the way `DesktopRoot` stacks them. */
@Composable
private fun CallWindow(component: DesktopComponent, mode: ThemeMode, place: CallPlace, open: String, over: @Composable () -> Unit) {
    Stage(component, mode) {
        CompositionLocalProvider(LocalCallPlace provides place, LocalCallDeviceSelector provides SampleDevices) {
            CallOverlay(component.calls, component.groupCalls) {
                val navigation = remember { NavigationHandlerImpl() }
                val pane = rememberNavController()
                MainWindow(navigation, component.shellCommands, component.observeUnreadCount(), pane, topInset = 40.dp)
                LaunchedEffect(open) {
                    pane.currentBackStackEntryFlow.first()
                    pane.openInPane(Destinations.chatRoute(open))
                }
            }
            over()
        }
    }
}

/** Made-up devices, so a render neither lists this computer's nor asks it for the camera. */
private object SampleDevices : CallDeviceSelector {
    override fun devices(kind: DeviceKind) = when (kind) {
        DeviceKind.MICROPHONE -> listOf("Built-in microphone", "USB headset")
        DeviceKind.SPEAKER -> listOf("Built-in speakers", "USB headset")
        DeviceKind.CAMERA -> listOf("Built-in camera")
    }.map { MediaDevice(it, it) }

    override fun selected(kind: DeviceKind): String? = null

    override fun select(kind: DeviceKind, id: String) = Unit
}

internal fun moreShots(component: DesktopComponent) {
    capture(Shot("global", "attachment-viewer", "image", "com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerScreen", "A picture of a chat full screen.")) { mode ->
        PaneStage(component, mode, Destinations.attachmentViewerRoute(Fake.alexChat, "att-image", true))
    }

    capture(Shot("global", "clock-fault-banner", "default", "com.nyx.nyxchat.ui.update.ClockFaultStrip", "The strip over the signed-in app that says the computer's clock is wrong, with a button to the date settings.")) { mode ->
        val useCase = mock<ObserveClockFaultUseCase>()
        whenever(useCase()).thenReturn(MutableStateFlow(true))
        Stage(component, mode) {
            Box(Modifier.fillMaxSize()) {
                ChatsScreen()
                Column { ClockFaultStrip(onOpenSettings = {}, viewModel = ClockFaultViewModel(useCase)) }
            }
        }
    }

    for ((state, locked) in listOf("recording" to false, "recording-locked" to true)) {
        capture(Shot("chat", "composer", state, "com.nyx.nyxchat.ui.chat.components.RecordingStrip", "The composer's row while a voice note is recorded: red dot, time, waveform and the slide to cancel hint, or the bin once locked, over the open chat."), manualClock = true) { mode ->
            Stage(component, mode) {
                Box(Modifier.fillMaxSize()) {
                    PaneHost(Destinations.chatRoute(Fake.alexChat))
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(com.nyx.nyxchat.ui.theme.NyxTheme.colors.background).padding(horizontal = 12.dp, vertical = 14.dp),
                    ) {
                        RecordingStrip(RecordingUi(elapsedMs = 12_000, levels = List(40) { 40 + it * 37 % 200 }, locked = locked, slide = 0.2f, onDiscard = {}), Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }

    if (PHONE) return
    capture(Shot("home", "two-pane", "chat-open", "com.nyx.nyxchat.desktop.DesktopRoot", "The signed-in window as it is used: the chat list on the left, scrolled to the top, and a chat open on the right."), act = {
        onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
    }) { mode -> ShellStage(component, mode, Destinations.chatRoute(Fake.alexChat)) }
    capture(Shot("home", "two-pane", "settings-open", "com.nyx.nyxchat.desktop.DesktopRoot", "The signed-in window with Settings open on the right."), act = {
        onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
    }) { mode -> ShellStage(component, mode, com.nyx.nyxchat.desktop.SETTINGS_PANE) }
}

@Composable
private fun PhoneCall() {
    val viewModel: CallViewModel = hiltViewModel()
    androidx.compose.runtime.DisposableEffect(viewModel) {
        viewModel.video.setScreenVisible(true)
        viewModel.onScreenVisible(true)
        onDispose {
            viewModel.onScreenVisible(false)
            viewModel.video.setScreenVisible(false)
        }
    }
    CallRoot(viewModel = viewModel, onClose = {})
}
