package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallMedia
import org.junit.Assert.assertEquals
import org.junit.Test

/** The transceiver directions of `docs/protocols/calls.md`, "Media": audio always sends and receives; video follows the media and the side. */
class MediaPlanTest {

    @Test
    fun `should give video the direction the media and the side call for`() {
        val sendRecv = TransceiverDirection.SEND_RECV
        val table = listOf(
            Triple(CallMedia.AUDIO, false, TransceiverDirection.INACTIVE),
            Triple(CallMedia.AUDIO, true, TransceiverDirection.RECV_ONLY),
            Triple(CallMedia.VIDEO, false, sendRecv),
            Triple(CallMedia.VIDEO, true, sendRecv),
        )
        table.forEach { (media, answering, video) ->
            assertEquals("$media answering=$answering", MediaPlan(audio = sendRecv, video = video), MediaPlan.forCall(media, answering))
        }
    }
}
