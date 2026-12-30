package com.nyx.nyxchat.desktop.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.nyx.nyxchat.desktop.shell.onEscape
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.ui.call.CallRoot
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.call.LocalCallPlace
import com.nyx.nyxchat.ui.call.UnderCall
import com.nyx.nyxchat.ui.call.WindowCallLook
import com.nyx.nyxchat.ui.call.underCall
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.components.GlassScene
import com.nyx.nyxchat.ui.gcall.GroupCallJoins
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import com.nyx.nyxchat.ui.platform.BackHandlers
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.window.WindowMenuHost
import com.nyx.nyxchat.ui.window.WindowMenuState
import kotlinx.coroutines.flow.drop

/**
 * Tells the calls that the signed-in window is there to be shared, with [windowButtons] lying over its top start, and leaves a running
 * call as a bar once something else is opened in [paneNavigation].
 */
@Composable
internal fun ShareWindowWithCall(paneNavigation: NavHostController, windowButtons: Dp = 0.dp) {
    val place = LocalCallPlace.current
    DisposableEffect(place, windowButtons) {
        place.windowShown(windowButtons)
        onDispose { place.windowGone() }
    }
    LaunchedEffect(place, paneNavigation) { paneNavigation.currentBackStackEntryFlow.drop(1).collect { place.aside = true } }
}

/**
 * The calls of the window over its [content]. A 1:1 call lies over part of it, as [WindowCallLook] places it; a group call takes the
 * whole window. The two never run together, so at most one of them shows.
 */
@Composable
fun CallOverlay(calls: CallController, groupCalls: GroupCallController, content: @Composable () -> Unit) {
    val call by calls.state.collectAsState()
    val group by groupCalls.state.collectAsState()
    val join by GroupCallJoins.requests.collectAsState()
    val place = LocalCallPlace.current
    var callClosed by remember { mutableStateOf(false) }
    LaunchedEffect(call.phase) { if (call.phase != CallPhase.ENDED) callClosed = false }
    val showsCall = call.phase != CallPhase.IDLE && !callClosed
    val showsGroup = !showsCall && (group.phase != GroupCallPhase.IDLE || join != null)
    LaunchedEffect(call.shownCall?.callId) { place.reset() }
    val menu = remember { WindowMenuState() }
    LaunchedEffect(showsCall) { if (!showsCall) menu.close() }
    // Escape of a call's own screen and of its menu; the screens of the window have theirs
    WindowMenuHost(menu, Modifier.onEscape { showsCall && BackHandlers.dispatch() }) {
        // A scene of the calls' own, so the bar of a call frosts the window under it; the window keeps a scene of its own
        GlassScene {
            Box(Modifier.fillMaxSize()) {
                GlassBackdrop(
                    modifier = Modifier.fillMaxSize().underCall(place.covers == UnderCall.WINDOW || showsGroup),
                    recording = showsCall && place.isAside,
                ) {
                    GlassScene(content)
                }
                if (showsCall) {
                    val viewModel: CallViewModel = hiltViewModel()
                    // Our camera and their picture run only while the call itself is on the screen, as with the phone's call screen left
                    val onScreen = !place.isAside
                    DisposableEffect(viewModel, onScreen) {
                        viewModel.video.setScreenVisible(onScreen)
                        onDispose { viewModel.video.setScreenVisible(false) }
                    }
                    DisposableEffect(viewModel) {
                        viewModel.onScreenVisible(true)
                        onDispose { viewModel.onScreenVisible(false) }
                    }
                    WindowCallLook(place) { CallRoot(viewModel = viewModel, onClose = { callClosed = true }) }
                } else if (showsGroup) {
                    // A pointer handler makes the window a hit target, so nothing of the chat under it can be clicked
                    Box(Modifier.fillMaxSize().background(NyxTheme.colors.background).pointerInput(Unit) {}) {
                        val viewModel: GroupCallViewModel = hiltViewModel()
                        DisposableEffect(viewModel) {
                            viewModel.onScreenVisible(true)
                            onDispose { viewModel.onScreenVisible(false) }
                        }
                        GroupCallRoot(viewModel = viewModel, join = join, onClose = GroupCallJoins::clear)
                    }
                }
            }
        }
    }
}
