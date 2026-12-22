package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.decode.ChildImageDecoder
import com.nyx.nyxchat.data.attachments.media.DecodedVoice
import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import com.nyx.nyxchat.data.attachments.media.VoiceTrack
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * [VoiceNoteDecoder] that never runs the system's AAC codec on a peer's bytes in this process: each note goes to a child
 * (`VoiceDecodeChildMain`) in the sandbox of the image decoder, and only the PCM comes back, checked against the limits of
 * [VoiceNoteDecoder.maxSamples] before it is allocated. A child that dies, answers wrongly or takes longer than
 * [timeoutMillis] fails the decode with an [IOException]; the child is killed whatever the outcome.
 */
class ChildVoiceNoteDecoder(
    private val start: () -> Process,
    private val timeoutMillis: Long = ChildImageDecoder.DECODE_TIMEOUT_MS,
) : VoiceNoteDecoder {
    override fun decode(track: VoiceTrack): DecodedVoice {
        val capacity = VoiceNoteDecoder.maxSamples(track)
        val child = start()
        try {
            val exchange = FutureTask { exchange(child, track, capacity) }
            Thread(exchange, "voice-decode-child").apply { isDaemon = true }.start()
            return DecodedVoice(track.sampleRate, exchange.get(timeoutMillis, TimeUnit.MILLISECONDS))
        } catch (e: TimeoutException) {
            throw IOException("The voice decoder took too long", e)
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException("The voice decoder failed", e.cause)
        } finally {
            child.destroyForcibly()
            child.inputStream.close()
        }
    }

    private fun exchange(child: Process, track: VoiceTrack, capacity: Int): ShortArray {
        try {
            child.outputStream.use { VoiceDecodeWire.writeRequest(it, track) }
        } catch (e: IOException) {
            // The child stopped reading or died; its reply, or the lack of one, says which.
        }
        return VoiceDecodeWire.readReply(child.inputStream, track.sampleRate, capacity)
    }
}
