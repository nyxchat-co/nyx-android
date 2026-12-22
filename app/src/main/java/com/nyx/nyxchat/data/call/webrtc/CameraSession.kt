package com.nyx.nyxchat.data.call.webrtc

import android.content.Context
import com.nyx.nyxchat.utils.logging.Logger
import livekit.org.webrtc.Camera2Enumerator
import livekit.org.webrtc.CameraVideoCapturer
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SurfaceTextureHelper
import livekit.org.webrtc.VideoSource
import livekit.org.webrtc.VideoTrack

/**
 * The camera of one call: a capturer feeding one [VideoTrack]. The track exists from the start
 * and stays disabled until the user turns the camera on; the capturer runs only while the camera
 * is wanted and the call screen is visible (`docs/protocols/calls.md`, "On the device", no camera foreground service type),
 * so turning the camera off or leaving the screen releases the device.
 */
internal class CameraSession(
    factory: PeerConnectionFactory,
    private val context: Context,
    egl: EglBase,
    private val onChange: (capturing: Boolean) -> Unit,
    private val onFacing: (front: Boolean) -> Unit,
) {
    private val source: VideoSource = factory.createVideoSource(false)
    val track: VideoTrack = factory.createVideoTrack(TRACK_ID, source)
    private val helper = SurfaceTextureHelper.create("nyx-camera", egl.eglBaseContext)

    private var capturer: CameraVideoCapturer? = null
    private var wanted = false
    private var visible = true

    @Volatile private var front = true
    private var disposed = false

    @Synchronized
    fun setWanted(value: Boolean) {
        wanted = value
        apply()
    }

    @Synchronized
    fun setVisible(value: Boolean) {
        visible = value
        apply()
    }

    @Synchronized
    fun switchCamera() {
        val running = capturer
        if (running == null) {
            setFront(!front)
            return
        }
        running.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) = setFront(isFrontCamera)

            override fun onCameraSwitchError(errorDescription: String?) = Unit
        })
    }

    private fun setFront(value: Boolean) {
        front = value
        onFacing(value)
    }

    @Synchronized
    fun dispose() {
        if (disposed) return
        disposed = true
        stop()
        helper.dispose()
        track.dispose()
        source.dispose()
    }

    private fun apply() {
        if (disposed) return
        val on = wanted && visible
        track.setEnabled(on)
        if (on && capturer == null) {
            start()
        } else if (!on && capturer != null) {
            stop()
        }
        onChange(capturer != null)
    }

    private fun start() {
        try {
            val enumerator = Camera2Enumerator(context)
            val name = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) == front }
                ?: enumerator.deviceNames.firstOrNull()
                ?: return
            val created = enumerator.createCapturer(name, null) ?: return
            created.initialize(helper, context, source.capturerObserver)
            created.startCapture(WIDTH, HEIGHT, FPS)
            capturer = created
            setFront(enumerator.isFrontFacing(name))
        } catch (e: RuntimeException) {
            // Permission revoked, or the camera is taken: the call goes on without video
            Logger.w(TAG, "The camera did not start: ${e.javaClass.simpleName}")
        }
    }

    private fun stop() {
        val running = capturer ?: return
        capturer = null
        try {
            running.stopCapture()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        running.dispose()
    }

    private companion object {
        const val TAG = "CameraSession"
        const val TRACK_ID = "video0"
        const val WIDTH = 960
        const val HEIGHT = 540
        const val FPS = 24
    }
}
