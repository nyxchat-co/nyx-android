package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView

/** Shows the picture [create] makes, and gives it to [release] when the tile leaves the composition or [key] changes. */
@Composable
fun NativeVideo(key: Any?, create: (PlatformContext) -> PlatformView, release: (PlatformView) -> Unit, modifier: Modifier = Modifier) {
    var created by remember(key) { mutableStateOf<PlatformView?>(null) }
    AndroidView(factory = { context -> create(context).also { created = it } }, modifier = modifier)
    DisposableEffect(key) { onDispose { created?.let(release) } }
}
