package com.nyx.nyxchat.data.call.webrtc

import com.nyx.nyxchat.domain.call.CallClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.VideoSink

/**
 * Tells whether the peer's video track still delivers pictures. A track that stops sending (the
 * peer turned the camera off, or the network stalled) keeps its last frame on the renderer, so the
 * frames are timed locally: [live] is false until a frame arrives and goes false again once none has
 * for [PAUSED_AFTER_MS]. The peer is told nothing and nothing is sent.
 */
internal class RemoteFrameWatch(
    private val scope: CoroutineScope,
    private val clock: CallClock,
) : VideoSink {

    private val mutableLive = MutableStateFlow(false)
    val live: StateFlow<Boolean> = mutableLive.asStateFlow()

    @Volatile
    private var lastFrameMs = 0L
    private var ticker: Job? = null

    @Synchronized
    fun start() {
        if (ticker != null) return
        ticker = scope.launch {
            while (true) {
                delay(CHECK_MS)
                if (mutableLive.value && clock.elapsedRealtimeMs() - lastFrameMs >= PAUSED_AFTER_MS) mutableLive.value = false
            }
        }
    }

    @Synchronized
    fun stop() {
        ticker?.cancel()
        ticker = null
        mutableLive.value = false
    }

    override fun onFrame(frame: VideoFrame) {
        lastFrameMs = clock.elapsedRealtimeMs()
        mutableLive.value = true
    }

    companion object {
        const val PAUSED_AFTER_MS = 1_000L
        private const val CHECK_MS = 250L
    }
}
