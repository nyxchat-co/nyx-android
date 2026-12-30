package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.VideoSlot
import com.nyx.nyxchat.ui.platform.NativeVideo
import com.nyx.nyxchat.ui.theme.NyxTheme

private val SelfViewSize = DpSize(104.dp, 144.dp)
private val SelfViewInset = 16.dp

/**
 * The peer's picture fills the stage and ours sits in a corner; while the peer shares its screen ([remoteScreen]) the picture is drawn whole and can be zoomed; both draw only while their track carries
 * video, and only while the call is named: a generic call (a locked keyguard, a due app lock) shows a
 * placeholder and no picture of either side, in the full window and in picture-in-picture alike. The
 * media keeps running underneath (`docs/protocols/calls.md`, "State machine").
 */
@Composable
internal fun VideoStage(
    video: CallVideo,
    named: Boolean,
    remote: Boolean,
    local: Boolean,
    remoteScreen: Boolean,
    modifier: Modifier,
    selfViewTop: Dp = 0.dp,
    selfView: Modifier = Modifier.padding(SelfViewInset).size(SelfViewSize),
) {
    Box(modifier = modifier) {
        if (!named) {
            if (remote || local) Box(modifier = Modifier.fillMaxSize().background(NyxTheme.colors.content.copy(alpha = 0.06f)))
            return@Box
        }
        if (remote && remoteScreen) {
            PinchZoom(Modifier.fillMaxSize()) { VideoView(video, VideoSlot.REMOTE, whole = true, Modifier.fillMaxSize()) }
        } else if (remote) {
            VideoView(video, VideoSlot.REMOTE, whole = false, Modifier.fillMaxSize())
        }
        if (local) {
            VideoView(
                video,
                VideoSlot.LOCAL,
                whole = false,
                Modifier.align(Alignment.TopEnd).padding(top = selfViewTop).then(selfView).clip(RoundedCornerShape(16.dp)),
            )
        }
    }
}

@Composable
private fun VideoView(video: CallVideo, slot: VideoSlot, whole: Boolean, modifier: Modifier) {
    NativeVideo(slot to whole, { context -> video.createView(context, slot, whole) }, video::release, modifier)
}
