package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.data.call.LinkState
import com.nyx.nyxchat.data.call.PeerLink
import com.nyx.nyxchat.data.call.PeerLinkEvents
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.PeerLinkFactory
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.domain.call.model.IceCandidate
import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.NativeLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.navia_call.CallException
import uniffi.navia_call.IceServer
import uniffi.navia_call.PeerLinkInterface
import uniffi.navia_call.VideoCodec
import javax.inject.Inject
import javax.inject.Singleton
import uniffi.navia_call.PeerLink as NativePeerLink
import uniffi.navia_call.PeerLinkEvents as NativeEvents

/**
 * Creates [RustPeerLink]s over the navia call library, which is relay-only. The video codecs offered are fixed here: VP8 only, as
 * on the phones. H.264 and H.265 are not in the type the library takes, so they cannot be negotiated.
 */
@Singleton
class RustPeerLinkFactory internal constructor(
    private val video: RustCallVideo,
    private val load: () -> Unit,
    private val open: (List<IceServer>, List<VideoCodec>, NativeEvents) -> PeerLinkInterface,
) : PeerLinkFactory {
    @Inject
    constructor(video: RustCallVideo) : this(video, { NativeLibrary.getInstance(LIBRARY) }, ::NativePeerLink)

    override fun preload() {
        try {
            load()
        } catch (e: LinkageError) {
            Logger.e(TAG, "The call library did not load: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun create(config: RelayPeerConfig, events: PeerLinkEvents): PeerLink {
        val native = try {
            withContext(Dispatchers.IO) { open(config.toNative(), CODECS, events.toNative()) }
        } catch (e: CallException) {
            throw PeerLinkException("the peer connection could not be created")
        } catch (e: LinkageError) {
            throw PeerLinkException("the call library did not load")
        }
        video.attach(native)
        return RustPeerLink(native, video)
    }

    private fun PeerLinkEvents.toNative() = object : NativeEvents {
        override fun onLocalCandidate(candidate: uniffi.navia_call.IceCandidate) = nativeCallback(TAG, "local candidate") {
            this@toNative.onLocalCandidate(IceCandidate(candidate.candidate, candidate.sdpMid?.ifEmpty { null }, candidate.sdpMlineIndex))
        }

        override fun onGatheringComplete() = nativeCallback(TAG, "gathering complete") { this@toNative.onGatheringComplete() }

        override fun onState(state: uniffi.navia_call.LinkState) = nativeCallback(TAG, "link state") {
            LinkState.entries.firstOrNull { it.name == state.name }?.let(this@toNative::onConnection)
        }

        override fun onSelectedPairChanged() = nativeCallback(TAG, "selected pair") { this@toNative.onSelectedPairChanged() }

        override fun onScreenShareEnded() = nativeCallback(TAG, "screen share ended") { this@toNative.onScreenShareEnded() }
    }

    internal companion object {
        private const val TAG = "RustPeerLinkFactory"
        private const val LIBRARY = "navia_call"

        val CODECS = listOf(VideoCodec.VP8)
    }
}
