package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.data.attachments.media.video.DecodeCommand
import com.nyx.nyxchat.data.attachments.media.video.DecodeFailure
import com.nyx.nyxchat.data.attachments.media.video.DecodeOutput
import com.nyx.nyxchat.data.attachments.media.video.VideoDecodeWire
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.system.exitProcess

/**
 * The entry point of the child [com.nyx.nyxchat.data.attachments.media.video.ChildMediaDecodeSession] starts for one video: it opens the system's H.264
 * and AAC decoders for the configuration it is sent, then decodes the access units it is sent, in the sandbox of the image decoder, and answers
 * on standard output. A unit that does not decode, or a command that breaks a cap, ends it with a failure the parent reads, not with a crash; so does
 * a system with no such decoder. Commands and outputs carry the epoch of the run: those of an earlier one are dropped, so a seek never shows a
 * frame of before it.
 */
fun main() {
    val reply = BufferedOutputStream(System.out)
    System.setOut(System.err)
    val input = BufferedInputStream(System.`in`)
    try {
        run(input, reply)
    } catch (e: IOException) {
        fail(reply, DecodeFailure.DECODER)
    } catch (e: RuntimeException) {
        fail(reply, DecodeFailure.DECODER)
    } catch (e: OutOfMemoryError) {
        fail(reply, DecodeFailure.DECODER)
    } catch (e: LinkageError) {
        fail(reply, DecodeFailure.UNSUPPORTED)
    }
    exitProcess(0)
}

private fun fail(reply: OutputStream, reason: DecodeFailure) {
    try {
        VideoDecodeWire.writeOutput(reply, DecodeOutput.Failed(reason))
    } catch (e: IOException) {
        // The parent is gone: there is nobody to tell
    }
}

private fun run(input: BufferedInputStream, reply: OutputStream) {
    val open = VideoDecodeWire.readCommand(input) as? DecodeCommand.Open ?: throw IOException("The first command was not an open")
    if (!System.getProperty("os.name").startsWith("Mac")) return fail(reply, DecodeFailure.UNSUPPORTED)
    VideoToolboxDecoder(open.config).use { video ->
        val audio = open.config.audio?.let { CoreAudioAacStream(it.sampleRate, it.channels) }
        try {
            VideoDecodeWire.writeOutput(reply, DecodeOutput.Ready)
            var epoch = 0
            while (true) {
                when (val command = VideoDecodeWire.readCommand(input) ?: return) {
                    is DecodeCommand.Open -> throw IOException("A second open")
                    is DecodeCommand.Video -> if (command.epoch == epoch) {
                        if (!wholeNalUnits(command.avcc, open.config.nalLengthSize)) throw IOException("An access unit that is not whole NAL units")
                        for (picture in video.decode(command.avcc, command.ptsUs)) {
                            VideoDecodeWire.writeOutput(reply, DecodeOutput.Frame(epoch, picture.ptsUs, picture.width, picture.height, picture.bgra))
                        }
                    }
                    is DecodeCommand.Audio -> if (command.epoch == epoch) {
                        val pcm = audio?.decode(command.aac) ?: throw IOException("Sound for a video without a sound track")
                        VideoDecodeWire.writeOutput(reply, DecodeOutput.Pcm(epoch, command.ptsUs, pcm))
                    }
                    is DecodeCommand.Reset -> {
                        epoch = command.epoch
                        video.reset()
                        audio?.reset()
                    }
                    is DecodeCommand.Drain -> if (command.epoch == epoch) VideoDecodeWire.writeOutput(reply, DecodeOutput.Drained(epoch))
                }
            }
        } finally {
            audio?.close()
        }
    }
}

/** Whether [unit] is NAL units that fill it exactly, each with its length in front and none of them empty: a unit cut short never reaches the decoder. */
private fun wholeNalUnits(unit: ByteArray, lengthSize: Int): Boolean {
    var at = 0
    while (at < unit.size) {
        if (unit.size - at < lengthSize) return false
        var length = 0L
        for (i in 0 until lengthSize) length = (length shl 8) or (unit[at + i].toLong() and 0xFF)
        if (length == 0L || length > unit.size - at - lengthSize) return false
        at += lengthSize + length.toInt()
    }
    return true
}
