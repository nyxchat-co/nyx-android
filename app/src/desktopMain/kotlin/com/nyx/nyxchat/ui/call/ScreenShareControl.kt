package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.ChatMenuItem
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlinx.coroutines.launch

/** What sharing a screen needs of the desktop around the call window. */
interface ScreenShareHost {
    fun sources(): ScreenSources

    /** Opens the system's page where screen recording is allowed for Nyx. */
    fun openPermissionSettings()

    /** Keeps Nyx out of what [target] will show; returns once the share may start. */
    suspend fun prepare(target: ScreenTarget)
}

val LocalScreenShare = staticCompositionLocalOf<ScreenShareHost> { error("No screen sharing provided") }

/** Screen capture of the call library reaches X11 and the other desktops, and nothing of a Wayland session. */
internal fun screenCaptureAvailable(os: String, sessionType: String?): Boolean = !os.startsWith("Linux") || !sessionType.equals("wayland", ignoreCase = true)

private val captureAvailable = screenCaptureAvailable(System.getProperty("os.name"), System.getenv("XDG_SESSION_TYPE"))

/** The control that starts a share through the picker, and stops the one that runs. [onShare] gets the id of the chosen screen or window, or null to stop. It is not there on Wayland. */
@Composable
internal fun ScreenShareControl(sharing: Boolean, onShare: (String?) -> Unit) {
    if (!captureAvailable) return
    val host = LocalScreenShare.current
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    ControlButton(
        look = controlLook(CallControl.SCREEN, sharing),
        description = stringResource(if (sharing) R.string.call_screen_share_stop else R.string.call_screen_share_start),
        onClick = { if (sharing) onShare(null) else picking = true },
    )
    if (picking) {
        ScreenPicker(
            sources = remember { host.sources() },
            onPick = { target ->
                picking = false
                scope.launch {
                    host.prepare(target)
                    onShare(target.id)
                }
            },
            onOpenSettings = {
                picking = false
                host.openPermissionSettings()
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
fun ScreenPicker(sources: ScreenSources, onPick: (ScreenTarget) -> Unit, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    if (sources is ScreenSources.PermissionDenied) {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.call_screen_permission_title),
            message = stringResource(R.string.call_screen_permission_message),
            primaryButtonText = stringResource(R.string.call_screen_permission_open),
            secondaryButtonText = stringResource(R.string.button_cancel),
            onPrimaryClick = onOpenSettings,
            onSecondaryClick = onDismiss,
            onDismiss = onDismiss,
        )
        return
    }
    BottomSheetModal(title = stringResource(R.string.call_screen_picker_title), onDismiss = onDismiss) {
        when (sources) {
            is ScreenSources.Found -> if (sources.screens.isEmpty() && sources.windows.isEmpty()) {
                Note(R.string.call_screen_picker_empty)
            } else {
                Targets(R.string.call_screen_picker_screens, sources.screens, onPick)
                Targets(R.string.call_screen_picker_windows, sources.windows, onPick)
            }
            else -> Note(R.string.call_screen_picker_failed)
        }
    }
}

@Composable
private fun Targets(heading: Int, targets: List<ScreenTarget>, onPick: (ScreenTarget) -> Unit) {
    if (targets.isEmpty()) return
    Text(
        text = stringResource(heading),
        style = MaterialTheme.typography.labelLarge,
        color = NyxTheme.colors.content.copy(alpha = 0.7f),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
    targets.forEach { target ->
        ChatMenuItem(label = target.title, icon = if (target.isScreen) NyxIcons.ScreenShare else NyxIcons.AppWindow, onClick = { onPick(target) })
    }
}

@Composable
private fun Note(text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodyLarge,
        color = NyxTheme.colors.content,
        modifier = Modifier.padding(20.dp),
    )
}
