@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.ui.call.CallRoot
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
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
import com.nyx.nyxchat.ui.chat.components.VoiceRecordingIndicator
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
    connectedAtMs = if (connected) System.nanoTime() / 1_000_000 - 65_000 else null,
)

private fun participant(name: String, muted: Boolean, camera: Boolean, speaking: Boolean) =
    GroupCallParticipant("p-${name.lowercase()}", "did:example:${name.lowercase()}", name, null, muted, camera, speaking, true)

/** The in-call screens, driven by putting a state into the managers the call controllers wrap. */
internal fun callShots(component: DesktopComponent) {
    fun call(screen: String, state: String, description: String, value: CallState) {
        capture(Shot("calls", screen, state, "com.nyx.nyxchat.ui.call.CallRoot", description), act = {
            force(findDependency(component.calls, CallManager::class.java)!!, "mutableState", value)
        }) { mode ->
            Stage(component, mode) { PhoneCall() }
        }
        force(findDependency(component.calls, CallManager::class.java)!!, "mutableState", CallState())
    }
    call("incoming-call", "voice", "A call ringing: answer or decline.", CallState(phase = CallPhase.RINGING, call = view(CallDirection.INCOMING, CallMedia.AUDIO, false)))
    call("active-call", "voice", "A running voice call: caller, timer, mute, speaker, hang up.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.AUDIO, true)))
    call("active-call", "video", "A running video call: the remote picture, the own camera preview and the call controls.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.VIDEO, true)))
    call("active-call", "screen-sharing", "A running call while this phone shares its screen.", CallState(phase = CallPhase.ACTIVE, call = view(CallDirection.OUTGOING, CallMedia.VIDEO, true).copy(screenSharing = true)))
}

internal fun moreShots(component: DesktopComponent) {
    capture(Shot("chat", "message-context-menu", "default", "com.nyx.nyxchat.ui.chat.components.MessageItem", "The actions of one message (reply, react, copy, forward, delete), opened with a right click."), act = {
        onAllNodesWithText("Sounds good, I will update the file tonight.")[0].performMouseInput { rightClick() }
    }) { mode -> PaneStage(component, mode, Destinations.chatRoute(Fake.alexChat)) }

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
        capture(Shot("chat", "composer", state, "com.nyx.nyxchat.ui.chat.components.VoiceRecordingIndicator", "The composer's row while a voice note is recorded: red dot, timer and the slide to cancel hint, over the open chat."), manualClock = true) { mode ->
            Stage(component, mode) {
                Box(Modifier.fillMaxSize()) {
                    PaneHost(Destinations.chatRoute(Fake.alexChat))
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(com.nyx.nyxchat.ui.theme.NyxTheme.colors.background).padding(horizontal = 12.dp, vertical = 14.dp),
                    ) {
                        VoiceRecordingIndicator(elapsedMs = 12_000, slideProgress = 0.2f, locked = locked)
                    }
                }
            }
        }
    }

    if (PHONE) return
    capture(Shot("home", "two-pane", "chat-open", "com.nyx.nyxchat.desktop.DesktopRoot", "The signed-in window as it is used: the chat list on the left, scrolled to the top, and a chat open on the right."), act = {
        onAllNodes(hasScrollAction())[0].performScrollToIndex(0)
    }) { mode -> ShellStage(component, mode, Destinations.chatRoute(Fake.alexChat)) }
    capture(Shot("home", "two-pane", "settings-open", "com.nyx.nyxchat.desktop.DesktopRoot", "The signed-in window with Settings open on the right."), act = {
        onAllNodes(hasScrollAction())[0].performScrollToIndex(0)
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
    CallRoot(viewModel = viewModel, onClose = {}, onOpenCallLog = {})
}
