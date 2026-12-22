package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.data.call.PeerLink
import com.nyx.nyxchat.data.call.PeerLinkEvents
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.PeerLinkFactory
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.utils.logging.Logger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Creates [WebRtcPeerLink]s on the process's [WebRtcRuntime]. Construction touches no native
 * code; a library or factory that cannot be built is a [PeerLinkException] on [create].
 */
@Singleton
class WebRtcPeerLinkFactory @Inject constructor(
    private val runtime: WebRtcRuntime,
    private val video: WebRtcVideo,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : PeerLinkFactory {

    override fun preload() {
        try {
            runtime.preload()
        } catch (e: LinkageError) {
            Logger.e(TAG, "The WebRTC native library did not load: ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            Logger.e(TAG, "The WebRTC native library did not load: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun create(config: RelayPeerConfig, events: PeerLinkEvents): PeerLink {
        val factory = try {
            runtime.factory()
        } catch (e: LinkageError) {
            throw PeerLinkException("the WebRTC native library did not load")
        } catch (e: RuntimeException) {
            throw PeerLinkException("the PeerConnectionFactory could not be built")
        }
        return WebRtcPeerLink.create(factory, config, events, context, runtime.eglBase, video)
    }

    override fun released() {
        if (runtime.microphoneRecording) Logger.e(TAG, "The microphone is still recording with no call")
    }

    private companion object {
        const val TAG = "WebRtcPeerLinkFactory"
    }
}
