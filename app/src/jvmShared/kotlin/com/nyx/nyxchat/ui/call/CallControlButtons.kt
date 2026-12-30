package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.hasPermission
import com.nyx.nyxchat.ui.platform.openAppSettings
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.rememberPlatformContext

private const val CONTROL_ON_ALPHA = 0.2f
private const val HANG_UP_ROTATION = 135f

internal val ActionSize = 72.dp
internal val ControlTarget = 56.dp
internal val ControlGlyph = 28.dp

@Composable
internal fun CircleButton(fill: Modifier, description: String, onClick: () -> Unit, size: Dp = ActionSize, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .then(fill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
internal fun HangUp(glass: Boolean, onClick: () -> Unit) {
    CircleButton(
        fill = if (glass) Modifier.glassFill(CircleShape) else Modifier.background(NyxTheme.colors.danger, CircleShape),
        description = stringResource(R.string.call_hang_up),
        onClick = onClick,
    ) {
        NyxIcon(
            glyph = NyxIcons.PhoneFilled,
            contentDescription = null,
            modifier = Modifier.size(ControlGlyph).rotate(HANG_UP_ROTATION),
            tint = NyxTheme.colors.content,
        )
    }
}

@Composable
internal fun ControlButton(look: ControlLook, description: String, onClick: () -> Unit) {
    LocalCallLook.current.control?.let { window ->
        window(look, description, onClick)
        return
    }
    Box(
        modifier = Modifier
            .size(ControlTarget)
            .clip(CircleShape)
            .then(if (look.circled) Modifier.background(NyxTheme.colors.content.copy(alpha = CONTROL_ON_ALPHA)) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = look.circled
            },
        contentAlignment = Alignment.Center,
    ) {
        NyxIcon(glyph = look.glyph, contentDescription = null, modifier = Modifier.size(ControlGlyph), tint = NyxTheme.colors.content)
    }
}

@Composable
internal fun InCall(state: CallState, controls: CallControls, viewModel: CallViewModel, glassHangUp: Boolean) {
    val cameraOn = state.call?.cameraEnabled == true
    val toggleCamera = rememberCameraToggle(cameraOn, viewModel::setCamera)
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
            ControlButton(
                look = controlLook(CallControl.MUTE, controls.muted),
                description = stringResource(if (controls.muted) R.string.call_unmute else R.string.call_mute),
                onClick = { viewModel.setMuted(!controls.muted) },
            )
            if (controls.routes.size > 1) SpeakerControl(controls.route, controls.routes, viewModel::setRoute)
            CallDeviceMenu()
        }
        HangUp(glassHangUp) { viewModel.send(CallEvent.HangUp) }
        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly) {
            ControlButton(
                look = controlLook(CallControl.CAMERA, cameraOn),
                description = stringResource(if (cameraOn) R.string.call_camera_off else R.string.call_camera_on),
                onClick = toggleCamera,
            )
            if (cameraOn) {
                ControlButton(
                    look = controlLook(CallControl.FLIP, false),
                    description = stringResource(R.string.call_flip_camera),
                    onClick = { viewModel.video.switchCamera() },
                )
            }
            ScreenShareControl(sharing = state.call?.screenSharing == true, onShare = viewModel::setScreenShare)
        }
    }
}

/**
 * The camera control's tap: off when on, on when Nyx may use the camera, the system's question otherwise.
 * A refusal Android no longer asks about comes back at once, so it opens a dialog that leads to the app's settings.
 */
@Composable
internal fun rememberCameraToggle(cameraOn: Boolean, setCamera: (Boolean) -> Unit): () -> Unit {
    val context = rememberPlatformContext()
    var refused by remember { mutableStateOf(false) }
    val askCamera = rememberPermissionRequest { outcome ->
        when {
            outcome.granted[AppPermission.Camera] == true -> setCamera(true)
            !outcome.canAskAgain -> refused = true
        }
    }
    if (refused) {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.permission_camera_denied_title),
            message = stringResource(R.string.call_permission_camera),
            primaryButtonText = stringResource(R.string.call_screen_permission_open),
            secondaryButtonText = stringResource(R.string.button_cancel),
            onPrimaryClick = {
                refused = false
                openAppSettings(context)
            },
            onSecondaryClick = { refused = false },
            onDismiss = { refused = false },
        )
    }
    return {
        when {
            cameraOn -> setCamera(false)
            hasPermission(context, AppPermission.Camera) -> setCamera(true)
            else -> askCamera(listOf(AppPermission.Camera))
        }
    }
}

/** A tap toggles the speaker; with a Bluetooth or wired headset in reach it opens the route picker instead. */
@Composable
internal fun SpeakerControl(route: CallRoute?, routes: Set<CallRoute>, onRoute: (CallRoute) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val external = CallRoute.BLUETOOTH in routes || CallRoute.WIRED in routes
    ControlButton(
        look = speakerLook(route),
        description = stringResource(
            when (route) {
                CallRoute.BLUETOOTH, CallRoute.WIRED -> routeLabel(route)
                CallRoute.SPEAKER -> R.string.call_speaker_off
                CallRoute.EARPIECE, null -> R.string.call_speaker_on
            },
        ),
        onClick = { if (external) picking = true else onRoute(if (route == CallRoute.SPEAKER) CallRoute.EARPIECE else CallRoute.SPEAKER) },
    )
    if (picking) {
        BottomSheetModal(title = stringResource(R.string.call_audio_output), onDismiss = { picking = false }) {
            listOf(CallRoute.EARPIECE, CallRoute.SPEAKER, CallRoute.BLUETOOTH, CallRoute.WIRED).filter { it in routes }.forEach { option ->
                ChatMenuItem(
                    label = stringResource(routeLabel(option)),
                    icon = routeGlyph(option),
                    selected = option == route,
                    onClick = {
                        picking = false
                        onRoute(option)
                    },
                )
            }
        }
    }
}

private fun routeGlyph(route: CallRoute): NyxGlyph = when (route) {
    CallRoute.EARPIECE -> NyxIcons.Phone
    CallRoute.SPEAKER -> NyxIcons.Volume2
    CallRoute.BLUETOOTH -> NyxIcons.Bluetooth
    CallRoute.WIRED -> NyxIcons.Headphones
}

private fun routeLabel(route: CallRoute): Int = when (route) {
    CallRoute.EARPIECE -> R.string.call_route_earpiece
    CallRoute.SPEAKER -> R.string.call_route_speaker
    CallRoute.BLUETOOTH -> R.string.call_route_bluetooth
    CallRoute.WIRED -> R.string.call_route_wired
}
