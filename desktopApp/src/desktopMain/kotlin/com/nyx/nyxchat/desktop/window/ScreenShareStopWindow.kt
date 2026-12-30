package com.nyx.nyxchat.desktop.window

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.nyx.nyxchat.R
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.resources.LocalResourceLocale
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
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
            MyApplicationTheme { SharingBar(component.screenShare::stop) }
        }
    }
}

/** "You are sharing your screen", with the way to stop. */
@Composable
internal fun SharingBar(onStop: () -> Unit) {
    val colors = NyxTheme.colors
    Row(
        modifier = Modifier.fillMaxSize().background(colors.background).padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NyxIcon(glyph = NyxIcons.ScreenShare, contentDescription = null, tint = colors.content, modifier = Modifier.size(20.dp))
        Text(text = stringResource(R.string.desktop_sharing_notice), style = NoticeStyle, color = colors.content, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(colors.danger).clickable(role = Role.Button, onClick = onStop).padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = stringResource(R.string.desktop_sharing_stop), style = StopStyle, color = colors.onSolid)
        }
    }
}

private val NoticeStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
private val StopStyle = TextStyle(fontFamily = BricolageGrotesque, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp)
