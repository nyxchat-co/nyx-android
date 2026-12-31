package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.gcall.LatestFrameKeys
import com.nyx.nyxchat.ui.platform.FrameView
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.PlatformView
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import uniffi.navia_call.CallException
import uniffi.navia_call.DropReason
import uniffi.navia_call.FrameKeys
import uniffi.navia_call.FrameKeysInterface
import uniffi.navia_call.IceServer
import uniffi.navia_call.RoomEvent
import uniffi.navia_call.RoomInterface
import uniffi.navia_call.RoomListener
import uniffi.navia_call.VideoFrame
import uniffi.navia_call.VideoSink
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import uniffi.navia_call.Room as NativeRoom

/**
 * The room of a group call over the navia call library, the one place it is known on the desktop. The library joins relay-only and
 * puts every frame under the sender keys of [frameKeys]: HKDF, 256 bits, the `NYX-GCALL` magic bytes, a window and key ring of 16,
 * failure tolerance -1 and frames dropped while a key is missing, exactly as the phones' key provider is built. The data channel
 * is not encrypted by the library: the keys travel inside the pair ratchet. No name or attribute is sent, the pseudonym is the identity.
 * A dropped key is overwritten at every index of the ring, and the library takes the audio, screen and video of a pseudonym only while it holds a key ([RoomInterface.setProven]) or is a seat of our own account ([coverSubscribe]), whose frames stay shut.
 */
@Singleton
class RustGroupCallMedia internal constructor(
    private val connectRoom: suspend (String, String, List<IceServer>, FrameKeysInterface, RoomListener) -> RoomInterface,
    private val newKeys: (String) -> FrameKeysInterface,
    private val torRoute: () -> Boolean,
) : GroupCallMediaPort,
    GroupCallVideo {
    @Inject
    constructor(route: MediatorRouteStore) : this(
        { url, token, servers, keys, listener -> NativeRoom.connect(url, token, servers, keys as FrameKeys, listener) },
        ::FrameKeys,
        { route.isTor },
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutableEvents = MutableSharedFlow<GroupCallMediaEvent>(extraBufferCapacity = Int.MAX_VALUE)
    override val events: Flow<GroupCallMediaEvent> = mutableEvents

    private val lock = Any()
    private var keys: FrameKeysInterface? = null
    private val latestKeys = LatestFrameKeys()

    /** The pseudonyms a proof set a key for. Guarded by [lock]. */
    private val keyed = HashSet<String>()

    /** Our own account's seats, whose audio is taken with no key ([coverSubscribe]). Guarded by [lock]. */
    private val covered = HashSet<String>()

    private fun takes(): List<String> = (keyed + covered).toList()

    override fun coverSubscribe(pid: String) {
        synchronized(lock) {
            covered.add(pid)
            room?.setProven(takes())
        }
    }
    private var room: RoomInterface? = null
    private val views = HashMap<String?, FrameView>()
    private var screenView: FrameView? = null

    override val frameKeys = object : GroupCallFrameKeys {
        override fun setKey(pid: String, material: ByteArray, index: Int) {
            synchronized(lock) {
                latestKeys.put(pid, material, index)
                keyed.add(pid)
                keys?.setKey(pid, material, index)
                room?.setProven(takes())
            }
        }

        override fun ratchet(pid: String, index: Int): ByteArray? = synchronized(lock) { keys?.ratchet(pid, index) }

        override fun dropKey(pid: String) {
            synchronized(lock) {
                forget(pid)
                covered.remove(pid)
                room?.setProven(takes())
            }
        }
    }

    /** Forgets the key of [pid] and overwrites it at every index of the ring. Call under [lock]. */
    private fun forget(pid: String) {
        latestKeys.remove(pid)
        keyed.remove(pid)
        val random = SecureRandom()
        keys?.let { provider -> repeat(KEY_RING) { provider.setKey(pid, ByteArray(KEY_BYTES).also(random::nextBytes), it) } }
    }

    /** The session the room last showed for each pseudonym. Guarded by [lock]. */
    private val sessions = HashMap<String, String>()

    private val present: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun participants(): Set<String> = present.toSet()

    override suspend fun connect(grant: GroupCallGrant, pid: String, ratchetSalt: ByteArray, confirmed: () -> Boolean) {
        close()
        if (torRoute() && !confirmed()) {
            mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
            return
        }
        present.clear()
        synchronized(lock) { sessions.clear() }
        val provider = newKeys(String(ratchetSalt, Charsets.UTF_8))
        synchronized(lock) {
            keys = provider
            latestKeys.replay { id, key, index -> provider.setKey(id, key, index) }
        }
        val next = try {
            connectRoom(grant.sfuUrl, grant.token, grant.iceServers.map { IceServer(it.urls, it.username.orEmpty(), it.credential.orEmpty()) }, provider, listener)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CallException) {
            Logger.w(TAG, "Group call room not connected: ${e.javaClass.simpleName}")
            mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(if (e is CallException.NotRelayed) GroupCallFailure.MEDIA else GroupCallFailure.UNAVAILABLE))
            return
        }
        synchronized(lock) {
            room = next
            next.setProven(takes())
            views.forEach { (target, view) -> sink(next, target, view) }
            screenView?.let { screenSink(next, it) }
        }
        mutableEvents.tryEmit(GroupCallMediaEvent.Connected)
    }

    override suspend fun disconnect() {
        close()
        synchronized(lock) {
            latestKeys.clear()
            keyed.clear()
            covered.clear()
            sessions.clear()
        }
    }

    private suspend fun close() {
        val old = synchronized(lock) {
            keys = null
            room.also { room = null }
        } ?: return
        try {
            old.disconnect()
        } catch (e: CallException) {
            Logger.w(TAG, "Group call room did not close cleanly: ${e.javaClass.simpleName}")
        }
        (old as? AutoCloseable)?.close()
    }

    override fun setMicrophone(enabled: Boolean) {
        val current = synchronized(lock) { room } ?: return
        scope.launch { runCatching { current.setMicrophone(enabled) } }
    }

    override fun setCamera(enabled: Boolean) {
        val current = synchronized(lock) { room } ?: return
        scope.launch { runCatching { current.setCamera(enabled) } }
    }

    override fun flipCamera() = Unit

    override suspend fun setScreenShare(sourceId: String?): Boolean {
        val current = synchronized(lock) { room } ?: return false
        return try {
            current.setScreenShare(sourceId)
            true
        } catch (e: CallException) {
            Logger.w(TAG, "The screen did not switch: ${e.javaClass.simpleName}")
            false
        }
    }

    override suspend fun sendData(pid: String, payload: ByteArray): Boolean {
        val current = synchronized(lock) { room } ?: return false
        return try {
            current.sendData(pid, payload)
        } catch (e: CallException) {
            false
        }
    }

    override fun showVideoOf(visible: Set<String>, focused: String?) {
        val (current, proven) = synchronized(lock) { room to visible.filter { it in keyed } }
        current?.showVideoOf(proven, focused?.takeIf { it in proven })
    }

    override fun createView(context: PlatformContext, pid: String?): PlatformView {
        // Shown as in a mirror: our own camera and the others', whose facing is not signalled; a shared screen never is
        val view = FrameView(mirrored = true)
        synchronized(lock) {
            views[pid] = view
            room?.let { sink(it, pid, view) }
        }
        return view
    }

    override fun release(view: PlatformView) {
        synchronized(lock) {
            if (screenView === view) {
                screenView = null
                room?.setScreenSink(null, 0u)
                return
            }
            val target = views.entries.firstOrNull { it.value === view } ?: return
            views.remove(target.key)
            room?.setVideoSink(target.key, null, 0u)
        }
    }

    override fun createScreenView(context: PlatformContext, pid: String): PlatformView {
        val view = FrameView(mirrored = false, whole = true)
        synchronized(lock) {
            screenView = view
            room?.let { screenSink(it, view) }
        }
        return view
    }

    private fun screenSink(target: RoomInterface, view: FrameView) {
        target.setScreenSink(frameSink(view), SCREEN_MAX_EDGE)
    }

    private fun sink(target: RoomInterface, pid: String?, view: FrameView) {
        target.setVideoSink(pid, frameSink(view), MAX_EDGE)
    }

    private fun frameSink(view: FrameView) = object : VideoSink {
        override fun onFrame(frame: VideoFrame) = nativeCallback(TAG, "video frame") { view.show(frame.width.toInt(), frame.height.toInt(), frame.rotation.toInt(), frame.rgba) }
    }

    private val listener = object : RoomListener {
        override fun onEvent(event: RoomEvent) = nativeCallback(TAG, "room event") {
            val mapped = when (event) {
                is RoomEvent.Reconnecting -> GroupCallMediaEvent.Reconnecting
                is RoomEvent.Reconnected -> GroupCallMediaEvent.Reconnected
                is RoomEvent.Dropped -> GroupCallMediaEvent.Dropped(if (event.reason == DropReason.NOT_RELAYED) GroupCallFailure.MEDIA else GroupCallFailure.UNAVAILABLE)
                is RoomEvent.RemotePresent -> {
                    present(event)
                    return@nativeCallback
                }
                is RoomEvent.RemoteLeft -> {
                    left(event)
                    return@nativeCallback
                }
                is RoomEvent.Data -> GroupCallMediaEvent.Data(event.pid, event.payload)
                is RoomEvent.Speakers -> GroupCallMediaEvent.Speakers(event.pids.toSet())
                is RoomEvent.RemoteState -> GroupCallMediaEvent.RemoteState(event.pid, event.muted, event.camera)
                is RoomEvent.FrameFailure -> GroupCallMediaEvent.FrameFailure(event.pid, event.failing)
                is RoomEvent.RemoteScreen -> GroupCallMediaEvent.RemoteScreen(event.pid, event.sharing)
                is RoomEvent.ScreenShareEnded -> GroupCallMediaEvent.ScreenShareEnded
            }
            mutableEvents.tryEmit(mapped)
        }
    }

    /**
     * A session other than the one seen for the pseudonym is the old one leaving and a new one joining, and the new one holds no key
     * of the old. The library takes tracks only of the proven, so the set is handed to it again after every arrival.
     */
    private fun present(event: RoomEvent.RemotePresent) {
        val before = synchronized(lock) { sessions.put(event.pid, event.sid) }
        if (before == event.sid) return
        if (before != null) {
            synchronized(lock) { forget(event.pid) }
            mutableEvents.tryEmit(GroupCallMediaEvent.RemoteLeft(event.pid))
        }
        present.add(event.pid)
        mutableEvents.tryEmit(GroupCallMediaEvent.RemotePresent(event.pid, event.existing && before == null))
        synchronized(lock) { room?.setProven(takes()) }
    }

    /** The leave of a session that another one already replaced is no leave. */
    private fun left(event: RoomEvent.RemoteLeft) {
        val current = synchronized(lock) {
            val last = sessions[event.pid] == event.sid
            if (last) {
                sessions.remove(event.pid)
                forget(event.pid)
            }
            // The library drops the proof of the pseudonym on any leave, so the live session gets it back
            room?.setProven(takes())
            last
        }
        if (!current) return
        present.remove(event.pid)
        mutableEvents.tryEmit(GroupCallMediaEvent.RemoteLeft(event.pid))
    }

    private companion object {
        const val TAG = "RustGroupCallMedia"
        const val KEY_BYTES = 32
        const val KEY_RING = 16
        const val MAX_EDGE = 640u
        const val SCREEN_MAX_EDGE = 1920u
    }
}
