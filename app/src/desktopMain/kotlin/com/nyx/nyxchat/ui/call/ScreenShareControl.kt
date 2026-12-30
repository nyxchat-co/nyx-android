package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.ModalFrame
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.components.WindowTitle
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Inter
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
    val found = sources as? ScreenSources.Found
    var chosen by remember(sources) { mutableStateOf(found?.run { screens.firstOrNull() ?: windows.firstOrNull() }) }
    ModalFrame(onDismiss = onDismiss, scrolls = false, width = PickerWidth) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            WindowTitle(stringResource(R.string.call_screen_picker_title))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    found == null -> Note(R.string.call_screen_picker_failed)
                    chosen == null -> Note(R.string.call_screen_picker_empty)
                    else -> {
                        Targets(R.string.call_screen_picker_screens, found.screens, chosen) { chosen = it }
                        Targets(R.string.call_screen_picker_windows, found.windows, chosen) { chosen = it }
                    }
                }
            }
            WindowActions {
                FlatButton(text = stringResource(R.string.button_cancel), onClick = onDismiss, size = ButtonSize.Window)
                chosen?.let { target ->
                    GlassButton(text = stringResource(R.string.attachment_viewer_share), onClick = { onPick(target) }, size = ButtonSize.Window, icon = null)
                }
            }
        }
    }
}

/** The screens or the windows, three to a row. The system gives no picture of them, so a tile has its glyph. */
@Composable
private fun Targets(heading: Int, targets: List<ScreenTarget>, chosen: ScreenTarget?, onChoose: (ScreenTarget) -> Unit) {
    if (targets.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(heading),
            style = HeadingStyle,
            color = NyxTheme.colors.content.copy(alpha = 0.7f),
            modifier = Modifier.semantics { this.heading() },
        )
        targets.chunked(TILES_IN_ROW).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { Tile(it, it == chosen) { onChoose(it) } }
                repeat(TILES_IN_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun RowScope.Tile(target: ScreenTarget, selected: Boolean, onClick: () -> Unit) {
    val colors = NyxTheme.colors
    Column(
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.content.copy(alpha = if (selected) 0.1f else 0f))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(96.dp)
                .border(if (selected) 2.dp else 1.dp, colors.content.copy(alpha = if (selected) 1f else 0.15f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            NyxIcon(glyph = if (target.isScreen) NyxIcons.ScreenShare else NyxIcons.AppWindow, contentDescription = null, tint = colors.content, modifier = Modifier.size(28.dp))
        }
        Text(text = target.title, style = TileStyle, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Note(text: Int) {
    Text(
        text = stringResource(text),
        style = MaterialTheme.typography.bodyLarge,
        color = NyxTheme.colors.content,
    )
}

private val PickerWidth = 560.dp
private const val TILES_IN_ROW = 3
private val HeadingStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp)
private val TileStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
