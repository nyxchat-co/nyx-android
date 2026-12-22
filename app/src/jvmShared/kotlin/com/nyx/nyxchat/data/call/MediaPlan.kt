package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallMedia

/** A transceiver's direction, as `a=sendrecv` / `a=sendonly` / `a=recvonly` / `a=inactive` writes it. */
enum class TransceiverDirection {
    SEND_RECV,
    SEND_ONLY,
    RECV_ONLY,
    INACTIVE,
}

/**
 * The two transceivers every call negotiates (`docs/protocols/calls.md`, "Media"): audio, and video, whose
 * direction is what an upgrade changes.
 */
data class MediaPlan(val audio: TransceiverDirection, val video: TransceiverDirection) {
    companion object {
        /**
         * The plan for sending [media] (`docs/protocols/calls.md`, "Media"). Audio always sends and receives.
         * Video sends and receives when [media] is video. Otherwise the offering side leaves it
         * inactive, and the answering side takes the peer's video `recvonly`: a camera never
         * turns on because of a remote message.
         */
        fun forCall(media: CallMedia, answering: Boolean = false): MediaPlan = MediaPlan(
            audio = TransceiverDirection.SEND_RECV,
            video = when {
                media == CallMedia.VIDEO -> TransceiverDirection.SEND_RECV
                answering -> TransceiverDirection.RECV_ONLY
                else -> TransceiverDirection.INACTIVE
            },
        )
    }
}
