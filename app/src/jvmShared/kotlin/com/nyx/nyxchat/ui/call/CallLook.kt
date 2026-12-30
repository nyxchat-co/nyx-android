package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.model.AvatarRef

/**
 * What a desktop window draws of a 1:1 call in place of the phone's. A slot left null is the phone's.
 *
 * @param screen the whole of [CallRoot]; what the call does stays there
 * @param incoming the answer to a ring
 * @param control one of the controls of a call that is up
 */
@Immutable
internal class CallLook(
    val screen: (@Composable (CallScreenUi) -> Unit)? = null,
    val incoming: (@Composable (onDecline: () -> Unit, onAccept: () -> Unit, onAcceptAudioOnly: (() -> Unit)?) -> Unit)? = null,
    val control: (@Composable (look: ControlLook, description: String, onClick: () -> Unit) -> Unit)? = null,
)

internal val LocalCallLook = staticCompositionLocalOf { CallLook() }

/**
 * What [CallRoot] shows.
 *
 * @param state the last state that was a call, so an ending one stays readable until the screen closes
 * @param second the card of a caller who rings during the call
 * @param pinPad non-null while the PIN is asked for, which then is all there is to show
 */
internal class CallScreenUi(
    val state: CallState,
    val controls: CallControls,
    val name: String?,
    val avatar: AvatarRef?,
    val viewModel: CallViewModel,
    val second: (@Composable () -> Unit)?,
    val pinPad: (@Composable () -> Unit)?,
)
