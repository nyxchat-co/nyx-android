package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.VoiceNoteDecoder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import kotlin.system.exitProcess

/**
 * The entry point of the child [ChildVoiceNoteDecoder] starts for one voice note: it reads a request from standard input,
 * decodes the AAC with the codec of the system and answers on standard output. A note it cannot decode is a refusal, not a crash.
 */
fun main() {
    val reply = BufferedOutputStream(System.out)
    System.setOut(System.err)
    val os = System.getProperty("os.name")
    val decoder: VoiceNoteDecoder? = when {
        os.startsWith("Mac") -> CoreAudioVoiceNoteDecoder()
        os.startsWith("Windows") -> MediaFoundationVoiceNoteDecoder()
        else -> null
    }
    val track = VoiceDecodeWire.readRequest(BufferedInputStream(System.`in`))
    val decoded = try {
        if (track == null) null else decoder?.decode(track)
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: LinkageError) {
        null
    }
    VoiceDecodeWire.writeReply(reply, decoded?.sampleRate ?: 0, decoded?.samples)
    exitProcess(0)
}
