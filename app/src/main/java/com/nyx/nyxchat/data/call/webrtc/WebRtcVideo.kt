package com.nyx.nyxchat.data.call.webrtc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.nyx.nyxchat.domain.call.CallClock
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.VideoSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.SurfaceViewRenderer
import livekit.org.webrtc.VideoTrack
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Joins the pictures of the call to the views of the call screen. The link hands over the local
 * and the remote track as they appear; the screen asks for views at any time, and each view is
 * wired to whatever track its slot holds now and later. The remote picture counts as live only
 * while frames arrive ([RemoteFrameWatch]).
 */
@Singleton
class WebRtcVideo @Inject constructor(
    private val runtime: WebRtcRuntime,
) : CallVideo {

    private val views = HashMap<SurfaceViewRenderer, VideoSlot>()
    private var local: VideoTrack? = null
    private var remote: VideoTrack? = null
    private var camera: CameraSession? = null
    private var visible = true
    private var inPip = false
    private var held = false
    private var frontCamera = true
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val frames = RemoteFrameWatch(CoroutineScope(SupervisorJob() + Dispatchers.Default), CallClock { SystemClock.elapsedRealtime() })
    private val mutableLocal = MutableStateFlow(false)
    override val remoteVideoLive: StateFlow<Boolean> = frames.live
    override val localVideo: StateFlow<Boolean> = mutableLocal.asStateFlow()

    @Synchronized
    override fun createView(context: Context, slot: VideoSlot, whole: Boolean): View {
        val view = SurfaceViewRenderer(context)
        view.init(runtime.eglBase.eglBaseContext, null)
        view.setScalingType(if (slot == VideoSlot.REMOTE && !whole) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        view.setEnableHardwareScaler(true)
        // Shown as in a mirror: our front camera's preview, and the peer's camera, whose facing is not
        // signalled; a shared screen never is. Only the drawing is mirrored, never what is sent.
        view.setMirror(if (slot == VideoSlot.LOCAL) frontCamera else !whole)
        if (slot == VideoSlot.LOCAL) view.setZOrderMediaOverlay(true)
        views[view] = slot
        trackOf(slot)?.addSink(view)
        return view
    }

    @Synchronized
    override fun release(view: View) {
        val renderer = view as? SurfaceViewRenderer ?: return
        val slot = views.remove(renderer) ?: return
        trackOf(slot)?.removeSink(renderer)
        renderer.release()
    }

    @Synchronized
    override fun switchCamera() {
        camera?.switchCamera()
    }

    @Synchronized
    override fun setScreenVisible(visible: Boolean) {
        this.visible = visible
        applyCameraVisibility()
    }

    @Synchronized
    override fun setPictureInPicture(inPip: Boolean) {
        this.inPip = inPip
        applyCameraVisibility()
    }

    @Synchronized
    override fun setOnHold(held: Boolean) {
        this.held = held
        applyCameraVisibility()
    }

    private fun applyCameraVisibility() {
        camera?.setVisible(visible && !inPip && !held)
    }

    /** The call's camera, created with its link; the camera stays off until [CameraSession.setWanted]. */
    @Synchronized
    internal fun attachCamera(session: CameraSession) {
        camera = session
        session.setVisible(visible && !inPip && !held)
        setTrack(VideoSlot.LOCAL, session.track)
    }

    @Synchronized
    internal fun detachCamera(session: CameraSession) {
        if (camera !== session) return
        camera = null
        setTrack(VideoSlot.LOCAL, null)
        mutableLocal.value = false
        frontCamera = true
    }

    @Synchronized
    fun setRemoteTrack(track: VideoTrack?, receiving: Boolean) {
        remote?.removeSink(frames)
        setTrack(VideoSlot.REMOTE, track)
        if (track != null && receiving) {
            track.addSink(frames)
            frames.start()
        } else {
            frames.stop()
        }
    }

    fun onCapturing(capturing: Boolean) {
        mutableLocal.value = capturing
    }

    /** Called under the camera's lock, or on its thread: the views are updated from the main thread, so the two locks never nest. */
    fun onCameraFacing(front: Boolean) {
        main.post { mirrorLocal(front) }
    }

    @Synchronized
    private fun mirrorLocal(front: Boolean) {
        frontCamera = front
        views.filterValues { it == VideoSlot.LOCAL }.keys.forEach { it.setMirror(front) }
    }

    private fun trackOf(slot: VideoSlot): VideoTrack? = if (slot == VideoSlot.LOCAL) local else remote

    private fun setTrack(slot: VideoSlot, track: VideoTrack?) {
        val old = trackOf(slot)
        if (old === track) return
        views.filterValues { it == slot }.keys.forEach { view ->
            old?.removeSink(view)
            track?.addSink(view)
        }
        if (slot == VideoSlot.LOCAL) local = track else remote = track
    }
}
