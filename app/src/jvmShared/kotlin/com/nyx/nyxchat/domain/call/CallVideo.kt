package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import kotlinx.coroutines.flow.StateFlow

/** Which picture a video view draws. */
enum class VideoSlot { LOCAL, REMOTE }

/**
 * The pictures of a video call, for the call screen (`docs/protocols/calls.md`, "State machine"). The views are the
 * call layer's own; the screen only places them.
 */
interface CallVideo {
    /**
     * A view that draws [slot] until [release]; it shows nothing while that picture has no track. The picture fills the view,
     * cropped, unless [whole]: a shared screen is drawn whole, with bars where its shape differs.
     */
    fun createView(context: PlatformContext, slot: VideoSlot, whole: Boolean = false): PlatformView

    fun release(view: PlatformView)

    /** The peer's video track is receiving and its frames are arriving; false once none came for a second. */
    val remoteVideoLive: StateFlow<Boolean>

    /** Our camera is capturing. */
    val localVideo: StateFlow<Boolean>

    /** Front camera to back camera and back; no effect while the camera is off. */
    fun switchCamera()

    /** False pauses outgoing video while the call screen is off screen (`docs/protocols/calls.md`, "On the device"); true resumes it. */
    fun setScreenVisible(visible: Boolean)

    /**
     * The call window is a picture-in-picture window: the local camera stops, since the service holds no
     * `camera` type that would let it run there (`docs/protocols/calls.md`, "On the device"); true again brings it back.
     */
    fun setPictureInPicture(inPip: Boolean)

    /** Telecom holds the call: the camera stops sending while it does (`docs/protocols/calls.md`, "On the device"). */
    fun setOnHold(held: Boolean)
}
