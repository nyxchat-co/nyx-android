package com.nyx.nyxchat.data.gcall

import android.content.Context
import android.view.View
import com.nyx.nyxchat.data.call.webrtc.GroupCallWebRtc
import com.nyx.nyxchat.data.call.webrtc.WebRtcRuntime
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallFrameKeys
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import com.nyx.nyxchat.domain.gcall.GroupCallMediaPort
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.gcall.LatestFrameKeys
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import io.livekit.android.AudioOptions
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.RoomOptions
import io.livekit.android.audio.NoAudioHandler
import io.livekit.android.e2ee.BaseKeyProvider
import io.livekit.android.e2ee.E2EEOptions
import io.livekit.android.e2ee.KeyProviderKeySize
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.renderer.SurfaceViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.participant.RemoteParticipant
import io.livekit.android.room.track.RemoteTrackPublication
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.TrackPublication
import io.livekit.android.room.track.VideoQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import livekit.LivekitModels
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The room of a group call over the LiveKit Android SDK, the one place that library is known (`docs/protocols/group-calls.md`, "Media").
 *
 * - **Relay only.** The peer connection is configured with the relay transport policy and the TURN servers of the
 *   grant, and nothing else. After connecting, the selected candidate pair's local candidate must be `relay` with a
 *   relay protocol, or the call is dropped with [GroupCallFailure.MEDIA]. LiveKit offers no list of our own
 *   allocations to check an address against, so only the type is checked.
 * - **Frames.** Every participant's frames are AES-GCM encrypted by the SDK's frame cryptor under the sender key of
 *   [GroupCallKeys]; keys are set by pseudonym at index 0 and replaced in place, and the latest of each is replayed into every provider a
 *   reconnect makes. A dropped key is overwritten at every index of the ring. The key provider derives with HKDF and
 *   ratchets under the call id. Data packets are not encrypted by the SDK: the keys travel inside the pair ratchet.
 * - **Heard only when proven.** Nothing is subscribed by itself: a remote track is taken only when it is published GCM-encrypted and
 *   its pseudonym holds a key, which only a proof sets; a camera only while it is shown. The SDK plays a track published with no
 *   encryption as it comes, so such a track is never subscribed. The one exception to the key is the audio of a seat of our own
 *   account ([coverSubscribe]): it is taken with no key, so nothing of it is heard.
 * - **Sessions.** The SDK keys participants by identity, so a second session under the same pseudonym can replace the first in
 *   place. The participant sid is followed per pseudonym, and a new sid is a leave and a join.
 * - **No identity.** The pseudonym is the SDK identity; no name, no metadata and no attributes are sent.
 * - **VP8 only**, software codecs, as in the 1:1 engine, and no automatic audio routing: the call service owns the route.
 */
@Singleton
class LiveKitGroupCallMedia internal constructor(
    private val runtime: WebRtcRuntime,
    private val makeRoom: (ratchetSalt: ByteArray, confirmed: () -> Boolean) -> KeyedRoom,
) : GroupCallMediaPort,
    GroupCallVideo {
    @Inject
    constructor(@ApplicationContext context: Context, runtime: WebRtcRuntime, http: GroupCallHttpClient) : this(
        runtime,
        { ratchetSalt, confirmed -> liveKitRoom(context, runtime, http, ratchetSalt, confirmed) },
    )

    /** A room that is not connected yet, and the provider its frame cryptors take their keys from. */
    internal class KeyedRoom(val room: Room, val keys: BaseKeyProvider)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Unbounded: a dropped arrival, leave or key would cost a participant its key or its rotation, so the call's one collector gets every event
    private val mutableEvents = MutableSharedFlow<GroupCallMediaEvent>(extraBufferCapacity = Int.MAX_VALUE)
    override val events: Flow<GroupCallMediaEvent> = mutableEvents

    private val keyProviderLock = Any()
    private var keyProvider: BaseKeyProvider? = null
    private val latestKeys = LatestFrameKeys()

    /** The pseudonyms that hold a key: those a proof set one for. Guarded by [keyProviderLock]. */
    private val keyed = HashSet<String>()

    /** Our own account's seats, whose audio is taken with no key ([coverSubscribe]). Guarded by [keyProviderLock]. */
    private val covered = HashSet<String>()

    override val frameKeys = object : GroupCallFrameKeys {
        override fun setKey(pid: String, material: ByteArray, index: Int) {
            synchronized(keyProviderLock) {
                latestKeys.put(pid, material, index)
                keyed.add(pid)
                keyProvider?.rtcKeyProvider?.setKey(pid, index, material)
            }
            scope.launch { follow(pid) }
        }

        override fun ratchet(pid: String, index: Int): ByteArray? = synchronized(keyProviderLock) { keyProvider?.ratchetKey(pid, index) }

        override fun dropKey(pid: String) {
            synchronized(keyProviderLock) {
                latestKeys.remove(pid)
                keyed.remove(pid)
                covered.remove(pid)
                val random = SecureRandom()
                keyProvider?.rtcKeyProvider?.let { provider -> repeat(KEY_RING) { provider.setKey(pid, it, ByteArray(KEY_BYTES).also(random::nextBytes)) } }
            }
            scope.launch { follow(pid) }
        }
    }

    private fun isKeyed(pid: String): Boolean = synchronized(keyProviderLock) { pid in keyed }

    override fun coverSubscribe(pid: String) {
        synchronized(keyProviderLock) { covered.add(pid) }
        scope.launch { follow(pid) }
    }

    @Volatile
    private var room: Room? = null
    private var job: Job? = null
    private val facing = CameraFacing()
    private var localPid: String? = null

    // Touched on the main thread, where the room's events arrive
    private val sids = HashMap<String, String>()
    private var shown: Set<String> = emptySet()
    private var focused: String? = null
    private val views = HashMap<SurfaceViewRenderer, String?>()
    private val screens = HashMap<SurfaceViewRenderer, String>()

    override suspend fun connect(grant: GroupCallGrant, pid: String, ratchetSalt: ByteArray, confirmed: () -> Boolean) {
        close()
        val made = try {
            makeRoom(ratchetSalt, confirmed)
        } catch (e: LinkageError) {
            null
        } catch (e: Exception) {
            Logger.w(TAG, "Group call room not made: ${e.javaClass.simpleName}")
            null
        }
        if (made == null) {
            dropped(GroupCallFailure.MEDIA)
            return
        }
        val next = made.room
        if (!open(made, pid, attempt = currentCoroutineContext().job)) {
            next.release()
            return
        }
        val connected = try {
            next.connect(grant.sfuUrl, grant.token, ConnectOptions(autoSubscribe = false, rtcConfig = GroupCallWebRtc.relayConfig(grant.iceServers)))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Group call room not connected: ${e.javaClass.simpleName}")
            false
        }
        if (!connected) {
            // The next attempt is under another pseudonym, and this one must not come up late beside it
            if (room === next) close()
            dropped(GroupCallFailure.UNAVAILABLE)
            return
        }
        val relayed = relayOnly(next)
        // Its own event told of the loss, and the call may be on its way into another room
        if (room !== next || next.state == Room.State.DISCONNECTED) return
        if (!relayed) {
            close()
            dropped(GroupCallFailure.MEDIA)
            return
        }
        withContext(Dispatchers.Main.immediate) { next.remoteParticipants.values.forEach { announce(it, existing = true) } }
        mutableEvents.tryEmit(GroupCallMediaEvent.Connected)
    }

    /** Says why the attempt came to nothing, unless it was given up: the call is over then, or in another room. */
    private suspend fun dropped(failure: GroupCallFailure) {
        currentCoroutineContext().ensureActive()
        mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(failure))
    }

    /** Makes [made] the room of the call, but not for an [attempt] given up while it was being made: [close] found no room then. */
    @Synchronized
    private fun open(made: KeyedRoom, pid: String, attempt: Job): Boolean {
        if (!attempt.isActive) return false
        synchronized(keyProviderLock) {
            keyProvider = made.keys
            latestKeys.replay { id, key, index -> made.keys.rtcKeyProvider.setKey(id, index, key) }
        }
        localPid = pid
        room = made.room
        job = scope.launch { listen(made.room) }
        return true
    }

    override suspend fun disconnect() {
        close()
        synchronized(keyProviderLock) {
            latestKeys.clear()
            keyed.clear()
            covered.clear()
        }
    }

    private suspend fun close() {
        val old = synchronized(this) {
            facing.reset()
            views.filterValues { it == null }.keys.forEach { it.setMirror(true) }
            job?.cancel()
            job = null
            room.also { room = null }
        } ?: return
        old.disconnect()
        old.release()
        synchronized(keyProviderLock) { keyProvider = null }
        localPid = null
        // Also for an attempt that is given up here: the next room would take the sessions of this one for its own
        withContext(NonCancellable + Dispatchers.Main.immediate) { sids.clear() }
    }

    override fun setMicrophone(enabled: Boolean) {
        val current = room ?: return
        scope.launch { runCatching { current.localParticipant.setMicrophoneEnabled(enabled) } }
    }

    override fun setCamera(enabled: Boolean) {
        val current = room ?: return
        scope.launch { runCatching { current.localParticipant.setCameraEnabled(enabled) } }
    }

    @Synchronized
    override fun flipCamera() {
        val current = room ?: return
        val track = current.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? io.livekit.android.room.track.LocalVideoTrack ?: return
        facing.flip()
        track.switchCamera(position = if (facing.front) io.livekit.android.room.track.CameraPosition.FRONT else io.livekit.android.room.track.CameraPosition.BACK)
        views.filterValues { it == null }.keys.forEach { it.setMirror(facing.front) }
    }

    override suspend fun sendData(pid: String, payload: ByteArray): Boolean {
        val current = room ?: return false
        return current.localParticipant.publishData(payload, topic = TOPIC, identities = listOf(Participant.Identity(pid))).isSuccess
    }

    override fun participants(): Set<String> = room?.remoteParticipants?.values?.mapNotNull { it.identity?.value }?.toSet().orEmpty()

    override fun showVideoOf(visible: Set<String>, focused: String?) {
        scope.launch {
            shown = visible
            this@LiveKitGroupCallMedia.focused = focused
            room?.remoteParticipants?.values?.forEach(::subscribe)
        }
    }

    private fun follow(pid: String) {
        room?.remoteParticipants?.values?.firstOrNull { it.identity?.value == pid }?.let(::subscribe)
    }

    /** Takes the tracks of [participant] that may be played and leaves the others: see "Heard only when proven". */
    private fun subscribe(participant: RemoteParticipant) {
        val pid = participant.identity?.value ?: return
        val proven = isKeyed(pid)
        val cover = synchronized(keyProviderLock) { pid in covered }
        participant.trackPublications.values.forEach { published ->
            val publication = published as? RemoteTrackPublication ?: return@forEach
            val camera = publication.source == Track.Source.CAMERA
            val taken = proven || (cover && publication.source == Track.Source.MICROPHONE)
            val wanted = taken && publication.encryptionType == LivekitModels.Encryption.Type.GCM && (!camera || pid in shown)
            if (publication.subscribed != wanted) publication.setSubscribed(wanted)
            if (wanted && camera) publication.setVideoQuality(if (pid == focused) VideoQuality.HIGH else VideoQuality.LOW)
        }
    }

    @Synchronized
    override fun createView(context: Context, pid: String?): View {
        val view = SurfaceViewRenderer(context)
        view.init(runtime.eglBase.eglBaseContext, null)
        GroupCallWebRtc.fill(view)
        view.setEnableHardwareScaler(false)
        // Only the drawing is mirrored, never what is sent
        view.setMirror(facing.mirrors(pid))
        views[view] = pid
        attach(view, pid)
        return view
    }

    @Synchronized
    override fun release(view: View) {
        val renderer = view as? SurfaceViewRenderer ?: return
        val sharer = screens.remove(renderer)
        if (sharer != null) {
            screenTrackOf(sharer)?.removeRenderer(renderer)
        } else {
            detach(renderer, views.remove(renderer))
        }
        renderer.release()
    }

    @Synchronized
    override fun createScreenView(context: Context, pid: String): View {
        val view = SurfaceViewRenderer(context)
        view.init(runtime.eglBase.eglBaseContext, null)
        GroupCallWebRtc.fit(view)
        view.setEnableHardwareScaler(false)
        screens[view] = pid
        screenTrackOf(pid)?.addRenderer(view)
        return view
    }

    private fun trackOf(pid: String?): io.livekit.android.room.track.VideoTrack? {
        val current = room ?: return null
        val publication = if (pid == null) current.localParticipant.getTrackPublication(Track.Source.CAMERA) else current.remoteParticipants.values.firstOrNull { it.identity?.value == pid }?.getTrackPublication(Track.Source.CAMERA)
        return publication?.track as? io.livekit.android.room.track.VideoTrack
    }

    private fun screenTrackOf(pid: String): io.livekit.android.room.track.VideoTrack? = room?.remoteParticipants?.values?.firstOrNull { it.identity?.value == pid }?.getTrackPublication(Track.Source.SCREEN_SHARE)?.track as? io.livekit.android.room.track.VideoTrack

    private fun attach(view: SurfaceViewRenderer, pid: String?) {
        trackOf(pid)?.addRenderer(view)
    }

    private fun detach(view: SurfaceViewRenderer, pid: String?) {
        trackOf(pid)?.removeRenderer(view)
    }

    @Synchronized
    private fun rewire() {
        views.forEach { (view, pid) ->
            detach(view, pid)
            attach(view, pid)
        }
        screens.forEach { (view, pid) ->
            screenTrackOf(pid)?.run {
                removeRenderer(view)
                addRenderer(view)
            }
        }
    }

    private suspend fun listen(room: Room) {
        room.events.collect { event ->
            when (event) {
                is RoomEvent.Reconnecting -> mutableEvents.tryEmit(GroupCallMediaEvent.Reconnecting)
                is RoomEvent.Reconnected -> {
                    if (relayOnly(room)) mutableEvents.tryEmit(GroupCallMediaEvent.Reconnected) else mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA))
                }
                is RoomEvent.Disconnected -> mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
                is RoomEvent.FailedToConnect -> mutableEvents.tryEmit(GroupCallMediaEvent.Dropped(GroupCallFailure.UNAVAILABLE))
                is RoomEvent.ParticipantConnected -> announce(event.participant, existing = false)
                is RoomEvent.ParticipantDisconnected -> event.participant.identity?.value?.let { pid ->
                    // The leave of a session that another session under the pseudonym already replaced is no leave
                    if (sids[pid] == event.participant.sid.value) {
                        sids.remove(pid)
                        mutableEvents.tryEmit(GroupCallMediaEvent.RemoteLeft(pid))
                    }
                }
                is RoomEvent.ActiveSpeakersChanged -> mutableEvents.tryEmit(GroupCallMediaEvent.Speakers(event.speakers.mapNotNull { it.identity?.value }.toSet()))
                is RoomEvent.DataReceived -> {
                    // A joiner's key can come before the room has told us of the joiner: the identity is in the packet
                    val pid = event.participant?.identity?.value ?: event.participantIdentity.ifEmpty { null }
                    if (pid != null && event.topic == TOPIC) mutableEvents.tryEmit(GroupCallMediaEvent.Data(pid, event.data))
                }
                is RoomEvent.TrackMuted -> trackState(event.participant, event.publication, muted = true)
                is RoomEvent.TrackUnmuted -> trackState(event.participant, event.publication, muted = false)
                is RoomEvent.TrackPublished -> {
                    (event.participant as? RemoteParticipant)?.let {
                        sessionOf(it)
                        subscribe(it)
                    }
                    trackState(event.participant, event.publication, muted = event.publication.muted)
                }
                is RoomEvent.TrackUnpublished -> trackState(event.participant, event.publication, muted = true)
                is RoomEvent.TrackSubscribed, is RoomEvent.TrackUnsubscribed, is RoomEvent.LocalTrackSubscribed -> rewire()
                is RoomEvent.TrackE2EEStateEvent -> event.participant.identity?.value?.let {
                    mutableEvents.tryEmit(GroupCallMediaEvent.FrameFailure(it, failing = event.state !in HEALTHY))
                }
                else -> Unit
            }
        }
    }

    private fun announce(participant: RemoteParticipant, existing: Boolean) {
        val pid = participant.identity?.value ?: return
        if (sids[pid] == participant.sid.value) return
        sessionOf(participant, existing)
        subscribe(participant)
        participant.trackPublications.values.forEach { trackState(participant, it, it.muted) }
    }

    /**
     * Follows the session of [participant]'s pseudonym: a first one is a join, and a sid other than the one seen before is the old
     * session leaving and a new one joining.
     */
    private fun sessionOf(participant: RemoteParticipant, existing: Boolean = false) {
        val pid = participant.identity?.value ?: return
        val sid = participant.sid.value
        val before = sids.put(pid, sid)
        if (before == sid) return
        if (before != null) mutableEvents.tryEmit(GroupCallMediaEvent.RemoteLeft(pid))
        mutableEvents.tryEmit(GroupCallMediaEvent.RemotePresent(pid, existing && before == null))
    }

    private fun trackState(participant: Participant, publication: TrackPublication, muted: Boolean) {
        val pid = participant.identity?.value ?: return
        if (participant is io.livekit.android.room.participant.LocalParticipant) return
        when (publication.source) {
            Track.Source.MICROPHONE -> mutableEvents.tryEmit(GroupCallMediaEvent.RemoteState(pid, muted = muted))
            Track.Source.CAMERA -> mutableEvents.tryEmit(GroupCallMediaEvent.RemoteState(pid, camera = !muted))
            Track.Source.SCREEN_SHARE -> mutableEvents.tryEmit(GroupCallMediaEvent.RemoteScreen(pid, sharing = !muted))
            else -> Unit
        }
    }

    /** The relay-only guard: both transports of the room must have selected a pair whose local candidate is a relay candidate. */
    private suspend fun relayOnly(room: Room): Boolean = GroupCallWebRtc.relayOnly(
        looks = GUARD_LOOKS,
        waitMs = GUARD_WAIT_MS,
        publisher = { room.getPublisherRTCStats(it) },
        subscriber = { room.getSubscriberRTCStats(it) },
    )

    private companion object {
        val HEALTHY = setOf(io.livekit.android.e2ee.E2EEState.OK, io.livekit.android.e2ee.E2EEState.NEW, io.livekit.android.e2ee.E2EEState.KEY_RATCHETED)
        const val TAG = "GroupCallMedia"
        const val TOPIC = "nyx"
        const val MAGIC = "NYX-GCALL"
        const val KEY_RING = 16
        const val KEY_BYTES = 32
        const val RATCHET_WINDOW = 16
        const val GUARD_LOOKS = 15
        const val GUARD_WAIT_MS = 1_000L

        fun liveKitRoom(context: Context, runtime: WebRtcRuntime, http: GroupCallHttpClient, ratchetSalt: ByteArray, confirmed: () -> Boolean): KeyedRoom {
            // The key provider is native too: a group call that is the first call of the process loads the library first
            runtime.prepareLiveKit()
            val provider = BaseKeyProvider(
                ratchetSalt = String(ratchetSalt, Charsets.UTF_8),
                uncryptedMagicBytes = MAGIC,
                ratchetWindowSize = RATCHET_WINDOW,
                enableSharedKey = false,
                failureTolerance = -1,
                keyRingSize = KEY_RING,
                discardFrameWhenCryptorNotReady = true,
                keyDerivationAlgorithm = GroupCallWebRtc.hkdf,
                keySize = KeyProviderKeySize.BITS_256,
            )
            val overrides = LiveKitOverrides(
                okHttpClient = http.create(confirmed),
                videoEncoderFactory = GroupCallWebRtc.encoderFactory(),
                videoDecoderFactory = GroupCallWebRtc.decoderFactory(),
                audioOptions = AudioOptions(audioHandler = NoAudioHandler()),
                eglBase = runtime.eglBase,
            )
            return KeyedRoom(LiveKit.create(context, RoomOptions(adaptiveStream = false, dynacast = false, e2eeOptions = E2EEOptions(keyProvider = provider)), overrides), provider)
        }
    }
}
