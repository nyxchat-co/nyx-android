package com.nyx.nyxchat.ui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import com.nyx.nyxchat.utils.rememberPlatformContext

@Composable
fun NativeVideo(key: Any?, create: (PlatformContext) -> PlatformView, release: (PlatformView) -> Unit, modifier: Modifier = Modifier) {
    val context = rememberPlatformContext()
    var view by remember(key) { mutableStateOf<PlatformView?>(null) }
    DisposableEffect(key) {
        val created = create(context)
        view = created
        onDispose {
            view = null
            release(created)
        }
    }
    Box(modifier) {
        (view as? FrameView)?.let { VideoTile(it, Modifier.fillMaxSize()) }
    }
}
