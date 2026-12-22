package com.nyx.nyxchat.ui.attachmentviewer

import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player

/**
 * The video of an open media3 player on a `SurfaceView` with `setSecure(true)`, since a SurfaceView
 * composites outside the window that `FLAG_SECURE` protects. The player is attached while the
 * view is on screen and detached when it leaves, so the frames never land anywhere else.
 */
data class Media3Video(val player: Player) : VideoSurface {
    @Composable
    override fun Draw(modifier: Modifier) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    setSecure(true)
                    player.setVideoSurfaceView(this)
                }
            },
            onRelease = { view -> player.clearVideoSurfaceView(view) },
            modifier = modifier,
        )
    }
}
