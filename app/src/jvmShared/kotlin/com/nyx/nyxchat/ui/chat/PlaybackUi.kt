package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable

/**
 * Where a voice note or a video stands, for the control that drives it.
 *
 * @property attachmentId the item playing, paused or ended.
 * @property isPlaying whether sound is coming out right now.
 * @property positionMs how far in it is.
 * @property durationMs how long it is: the descriptor's value until the player knows better.
 * @property speed the rate it plays at, in media time: [positionMs] and [durationMs] do not scale with it.
 */
@Immutable
data class PlaybackUi(
    val attachmentId: String,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float = 1f,
) {
    /** 0 to 1 of the way through, for a progress track. */
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)
}
