package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.VideoSlot
import com.nyx.nyxchat.ui.call.CallDeviceSelector
import com.nyx.nyxchat.ui.call.DeviceKind
import com.nyx.nyxchat.ui.platform.FrameView
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import uniffi.navia_call.CallException
import uniffi.navia_call.PeerLinkInterface
import uniffi.navia_call.VideoFrame
import uniffi.navia_call.VideoSink
import javax.inject.Inject
import javax.inject.Singleton
import uniffi.navia_call.VideoSlot as NativeSlot

/**
 * The pictures of the one 1:1 call there can be: a [FrameView] per slot, fed by the link's video sinks. The camera runs only
 * while the engine wants it and the call window is up and the call is not on hold; the requests are applied one at a time,
 * newest first, and none after [detach]. While no view shows the peer's picture its frames are still timed, which is how the
 * screen learns there is one to show.
 */
@Singleton
class RustCallVideo internal constructor(
    private val devices: CallDeviceSelector,
    private val clock: () -> Long,
) : CallVideo {
    @Inject
    constructor(devices: CallDeviceSelector) : this(devices, System::currentTimeMillis)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val views = HashMap<VideoSlot, FrameView>()
    private var link: PeerLinkInterface? = null
    private var wanted = false
    private var screenVisible = true
    private var held = false

    private var watcher: Job? = null
    private var camera: Job? = null
    private val cameraRequests = Channel<Boolean>(Channel.CONFLATED)

    @Volatile
    private var lastRemoteFrame = 0L

    private val remoteLive = MutableStateFlow(false)
    private val localOn = MutableStateFlow(false)
    override val remoteVideoLive: StateFlow<Boolean> = remoteLive
    override val localVideo: StateFlow<Boolean> = localOn

    @Synchronized
    fun attach(native: PeerLinkInterface) {
        link = native
        wanted = false
        views.forEach { (slot, view) -> sink(native, slot, view) }
        if (VideoSlot.REMOTE !in views) watchRemote(native)
        camera = scope.launch {
            var running = false
            var device: String? = null
            for (on in cameraRequests) {
                val chosen = devices.selected(DeviceKind.CAMERA)
                try {
                    // A running camera keeps its device, so another one takes a stop and a start
                    if (on && running && chosen != device) native.setCameraEnabled(false)
                    running = false
                    native.setCameraEnabled(on)
                    running = on
                    device = chosen
                } catch (e: CallException) {
                    Logger.w(TAG, "The camera did not switch: ${e.javaClass.simpleName}")
                    localOn.value = false
                }
            }
        }
        watcher = scope.launch {
            var chosen = devices.selected(DeviceKind.CAMERA)
            while (isActive) {
                delay(WATCH_MS)
                remoteLive.value = clock() - lastRemoteFrame < LIVE_MS
                // The menu chooses on the selector alone, so another camera is noticed here
                val camera = devices.selected(DeviceKind.CAMERA)
                if (camera != chosen) {
                    chosen = camera
                    synchronized(this@RustCallVideo) { applyCamera() }
                }
            }
        }
    }

    @Synchronized
    fun detach() {
        camera?.cancel()
        cameraRequests.tryReceive()
        link = null
        wanted = false
        localOn.value = false
        remoteLive.value = false
        views.values.forEach(FrameView::clear)
        watcher?.cancel()
    }

    @Synchronized
    fun wantCamera(enabled: Boolean) {
        wanted = enabled
        applyCamera()
    }

    @Synchronized
    override fun createView(context: PlatformContext, slot: VideoSlot, whole: Boolean): PlatformView {
        // Shown as in a mirror: our own camera and the peer's, whose facing is not signalled; a shared screen never is
        val view = FrameView(mirrored = slot == VideoSlot.LOCAL || !whole, whole = whole)
        views[slot] = view
        link?.let { sink(it, slot, view) }
        return view
    }

    @Synchronized
    override fun release(view: PlatformView) {
        val slot = views.entries.firstOrNull { it.value === view }?.key ?: return
        views.remove(slot)
        val native = link ?: return
        if (slot == VideoSlot.REMOTE) watchRemote(native) else native.setVideoSink(slot.toNative(), null, 0u)
    }

    @Synchronized
    override fun switchCamera() {
        val all = devices.devices(DeviceKind.CAMERA)
        val current = all.indexOfFirst { it.id == devices.selected(DeviceKind.CAMERA) }
        all.getOrNull((current + 1) % all.size.coerceAtLeast(1))?.let { devices.select(DeviceKind.CAMERA, it.id) }
    }

    @Synchronized
    override fun setScreenVisible(visible: Boolean) {
        screenVisible = visible
        applyCamera()
    }

    override fun setPictureInPicture(inPip: Boolean) = Unit

    @Synchronized
    override fun setOnHold(held: Boolean) {
        this.held = held
        applyCamera()
    }

    private fun applyCamera() {
        if (link == null) return
        val on = wanted && screenVisible && !held
        localOn.value = on
        cameraRequests.trySend(on)
    }

    private fun sink(native: PeerLinkInterface, slot: VideoSlot, view: FrameView) {
        native.setVideoSink(
            slot.toNative(),
            object : VideoSink {
                override fun onFrame(frame: VideoFrame) = nativeCallback(TAG, "video frame") { deliver(slot, view, frame) }
            },
            MAX_EDGE,
        )
    }

    /** A sink that only times the peer's frames, small since nobody looks at them. */
    private fun watchRemote(native: PeerLinkInterface) {
        native.setVideoSink(
            NativeSlot.REMOTE,
            object : VideoSink {
                override fun onFrame(frame: VideoFrame) {
                    lastRemoteFrame = clock()
                }
            },
            WATCH_EDGE,
        )
    }

    private fun deliver(slot: VideoSlot, view: FrameView, frame: VideoFrame) {
        if (slot == VideoSlot.REMOTE) lastRemoteFrame = clock()
        view.show(frame.width.toInt(), frame.height.toInt(), frame.rotation.toInt(), frame.rgba)
    }

    private fun VideoSlot.toNative(): NativeSlot = if (this == VideoSlot.LOCAL) NativeSlot.LOCAL else NativeSlot.REMOTE

    private companion object {
        const val TAG = "RustCallVideo"
        const val WATCH_MS = 500L
        const val LIVE_MS = 1_000L
        const val MAX_EDGE = 1280u
        const val WATCH_EDGE = 16u
    }
}
