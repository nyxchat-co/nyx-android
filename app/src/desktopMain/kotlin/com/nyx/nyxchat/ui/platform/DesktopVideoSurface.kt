package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.ui.attachmentviewer.VideoSurface

/** The viewer's [VideoSurface] on the desktop: the frames its player hands to [show], shown whole. */
class DesktopVideoSurface : VideoSurface {
    private val view = FrameView(mirrored = false, whole = true)

    @Composable
    override fun Draw(modifier: Modifier) = VideoTile(view, modifier)

    fun show(width: Int, height: Int, rotation: Int, bgra: ByteArray) = view.showBgra(width, height, rotation, bgra)
}
