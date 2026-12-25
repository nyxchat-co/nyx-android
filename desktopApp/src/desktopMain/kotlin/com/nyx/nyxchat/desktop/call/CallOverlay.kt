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
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.ui.call.CallRoot
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.gcall.GroupCallJoins
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The call window of the desktop: the screen of the call that is on, over the whole window, the way the phone's call activity takes the
 * whole screen. A 1:1 call and a group call never run together, so at most one of them shows.
 */
@Composable
fun CallOverlay(calls: CallController, groupCalls: GroupCallController) {
    val call by calls.state.collectAsState()
    val group by groupCalls.state.collectAsState()
    val join by GroupCallJoins.requests.collectAsState()
    var callClosed by remember { mutableStateOf(false) }
    LaunchedEffect(call.phase) { if (call.phase != CallPhase.ENDED) callClosed = false }
    val showsCall = call.phase != CallPhase.IDLE && !callClosed
    val showsGroup = !showsCall && (group.phase != GroupCallPhase.IDLE || join != null)
    if (!showsCall && !showsGroup) return
    // A pointer handler makes the window a hit target, so nothing of the chat under it can be clicked
    Box(Modifier.fillMaxSize().background(NyxTheme.colors.background).pointerInput(Unit) {}) {
        if (showsCall) {
            val viewModel: CallViewModel = hiltViewModel()
            DisposableEffect(viewModel) {
                viewModel.video.setScreenVisible(true)
                viewModel.onScreenVisible(true)
                onDispose {
                    viewModel.video.setScreenVisible(false)
                    viewModel.onScreenVisible(false)
                }
            }
            CallRoot(viewModel = viewModel, onClose = { callClosed = true })
        } else {
            val viewModel: GroupCallViewModel = hiltViewModel()
            DisposableEffect(viewModel) {
                viewModel.onScreenVisible(true)
                onDispose { viewModel.onScreenVisible(false) }
            }
            GroupCallRoot(viewModel = viewModel, join = join, onClose = GroupCallJoins::clear)
        }
    }
}
