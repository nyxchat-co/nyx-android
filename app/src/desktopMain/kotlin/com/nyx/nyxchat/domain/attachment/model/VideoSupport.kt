package com.nyx.nyxchat.domain.attachment.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What this computer can do with a video, found once per run and never persisted: [canPlay] when an operating-system H.264
 * decoder works, [canSend] when its encoder does as well. [gap] says what is missing, and is null when nothing is.
 */
data class VideoSupport(val canPlay: Boolean, val canSend: Boolean, val gap: Gap?) {

    enum class Gap {
        /** Nothing has looked yet. */
        NOT_CHECKED,

        /** No working H.264 decoder: a video neither plays nor is prepared for sending. */
        NO_DECODER,

        /** A decoder but no encoder: a video plays, and one attached goes as a file. */
        NO_ENCODER,
    }

    companion object {
        val NOT_CHECKED = VideoSupport(canPlay = false, canSend = false, gap = Gap.NOT_CHECKED)
        val FULL = VideoSupport(canPlay = true, canSend = true, gap = null)

        private val current = MutableStateFlow(NOT_CHECKED)

        /** What the last check found; [NOT_CHECKED] until one runs. */
        val state: StateFlow<VideoSupport> get() = current

        fun set(support: VideoSupport) {
            current.value = support
        }
    }
}
