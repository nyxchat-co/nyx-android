package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.ui.components.GlassBackdrop
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeController
import com.nyx.nyxchat.ui.inapp.NyxNotificationHost
import com.nyx.nyxchat.ui.inapp.rememberNoticeController

/** What [notifier] raises, at the top of [content], which its glass blurs. Place it inside a [com.nyx.nyxchat.ui.components.GlassScene]. */
@Composable
fun WindowNotices(
    notifier: InAppNotifier,
    modifier: Modifier = Modifier,
    controller: NoticeController = rememberNoticeController(),
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier) {
        var showing by remember { mutableStateOf(false) }
        GlassBackdrop(Modifier.fillMaxSize(), recording = showing, content = content)
        AboveModals { NyxNotificationHost(notifier, Modifier.align(Alignment.TopCenter), controller, onShowingChange = { showing = it }) }
    }
}
