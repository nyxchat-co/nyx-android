package com.nyx.nyxchat.desktop.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme

private val StopWindowSize = DpSize(340.dp, 72.dp)

/**
 * What stays on the screen while the Nyx window is hidden for a share: a small window on top of the rest that says so and stops the share.
 * Where the system has a call for it the window is left out of the capture too, as every Nyx window is.
 */
@Composable
fun ScreenShareStopWindow(component: DesktopComponent) {
    val hidden by component.screenShare.hidden.collectAsState()
    if (!hidden) return
    val locale by component.languages.locale.collectAsState()
    Window(
        onCloseRequest = component.screenShare::stop,
        title = stringResource(R.string.call_screen_sharing),
        state = rememberWindowState(size = StopWindowSize, position = WindowPosition.Aligned(Alignment.TopCenter)),
        undecorated = true,
        resizable = false,
        alwaysOnTop = true,
    ) {
        LaunchedEffect(window) { CaptureExclusion.exclude(window.windowHandle) }
        CompositionLocalProvider(LocalResourceLocale provides locale) {
            MyApplicationTheme {
                Row(
                    modifier = Modifier.fillMaxSize().background(NyxTheme.colors.background).padding(horizontal = Dimensions.spacingMedium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
                ) {
                    Text(
                        text = stringResource(R.string.call_screen_sharing),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NyxTheme.colors.content,
                        modifier = Modifier.weight(1f),
                    )
                    GlassButton(
                        text = stringResource(R.string.call_screen_share_stop),
                        onClick = component.screenShare::stop,
                        size = ButtonSize.Small,
                        icon = null,
                    )
                }
            }
        }
    }
}
