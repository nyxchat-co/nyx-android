package com.nyx.nyxchat.data.call.webrtc

import android.app.Application
import android.os.Build
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.call.LinkState
import com.nyx.nyxchat.data.call.PeerLinkEvents
import com.nyx.nyxchat.data.call.PeerLinkException
import com.nyx.nyxchat.data.call.RelayPeerConfig
import com.nyx.nyxchat.domain.call.grant
import com.nyx.nyxchat.domain.call.model.IceCandidate
import kotlinx.coroutines.test.runTest
import livekit.org.webrtc.ContextUtils
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Nothing native happens at process start or at injection (`docs/protocols/calls.md`, "State machine"): building the
 * runtime and the link factory initialises no `PeerConnectionFactory` and loads no library. The
 * native library cannot load on the JVM, so any native call here would throw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [Build.VERSION_CODES.R, Build.VERSION_CODES.VANILLA_ICE_CREAM])
class WebRtcRuntimeLazinessTest {

    private val context: Application = RuntimeEnvironment.getApplication()

    private fun linkFactory(): WebRtcPeerLinkFactory {
        val runtime = WebRtcRuntime(context)
        return WebRtcPeerLinkFactory(runtime, WebRtcVideo(runtime), context)
    }

    @Test
    fun `should build the runtime and the link factory without touching libwebrtc`() {
        val before = ContextUtils.getApplicationContext()

        linkFactory()

        assertSame("PeerConnectionFactory.initialize ran", before, ContextUtils.getApplicationContext())
    }

    @Test
    fun `should report a link it cannot create as a PeerLinkException, and let preload fail quietly`() = runTest {
        val factory = linkFactory()
        val config = requireNotNull(RelayPeerConfig.from(grant()))

        factory.preload()

        val failure = runCatching { factory.create(config, NoEvents) }.exceptionOrNull()

        assertTrue("expected a PeerLinkException, got $failure", failure is PeerLinkException)
    }

    private object NoEvents : PeerLinkEvents {
        override fun onLocalCandidate(candidate: IceCandidate) = Unit

        override fun onGatheringComplete() = Unit

        override fun onConnection(state: LinkState) = Unit

        override fun onSelectedPairChanged() = Unit
    }
}
