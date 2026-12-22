package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.domain.call.CallClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteFrameWatchTest {

    private fun TestScope.watch() = RemoteFrameWatch(backgroundScope, CallClock { testScheduler.currentTime })

    @Test
    fun `should call the picture paused after a second without a frame and live again on the next one`() = runTest {
        // Given - a track that delivers a frame
        val watch = watch().also { it.start() }
        assertFalse("live before any frame", watch.live.value)
        watch.onFrame(mock())
        assertTrue(watch.live.value)

        // When - frames keep arriving just inside the second
        advanceTimeBy(900)
        watch.onFrame(mock())
        advanceTimeBy(900)
        runCurrent()

        // Then
        assertTrue("live with a frame 900 ms ago", watch.live.value)

        // When - no frame for a second
        advanceTimeBy(250)
        runCurrent()

        // Then
        assertFalse("paused after 1000 ms", watch.live.value)

        // When - the peer's camera comes back
        watch.onFrame(mock())

        // Then
        assertTrue("live on the next frame", watch.live.value)
    }

    @Test
    fun `should not be live once the watch stops`() = runTest {
        val watch = watch().also { it.start() }
        watch.onFrame(mock())

        watch.stop()

        assertFalse(watch.live.value)
    }
}
