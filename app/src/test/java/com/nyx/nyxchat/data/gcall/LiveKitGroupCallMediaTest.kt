package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.call.webrtc.WebRtcRuntime
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallGrant
import com.nyx.nyxchat.domain.gcall.GroupCallMediaEvent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The native side of [LiveKitGroupCallMedia]: nothing native is touched before the call library is loaded. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LiveKitGroupCallMediaTest {

    @Test
    fun `a group call that is the first call since start loads the library before its key provider`() = runTest(UnconfinedTestDispatcher()) {
        // No native library on the JVM: anything native that runs before the load fails as on a fresh process
        val runtime: WebRtcRuntime = mock { on { prepareLiveKit() } doThrow UnsatisfiedLinkError("not loaded") }
        val media = LiveKitGroupCallMedia(RuntimeEnvironment.getApplication(), runtime, mock())
        val dropped = backgroundScope.launch { assertEquals(GroupCallMediaEvent.Dropped(GroupCallFailure.MEDIA), media.events.first()) }

        media.connect(GroupCallGrant("wss://sfu.example.org", "token", emptyList(), 60), "pid", "call".toByteArray()) { true }

        dropped.join()
    }
}
