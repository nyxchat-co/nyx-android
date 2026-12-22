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
 * The entry point of the child [com.nyx.nyxchat.data.attachments.media.video.ChildMediaDecodeSession] starts for one video on Windows:
 * the H.264 decoder and the AAC decoder of Media Foundation, in an AppContainer, over the wire of [VideoDecodeWire]. What a decoder
 * refuses, as a unit that does not decode or a system without the codecs, ends it with a failure the parent reads, not with a crash.
 * Commands and outputs carry the epoch of the run: those of an earlier one are dropped.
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
    if (!System.getProperty("os.name").startsWith("Windows")) return fail(reply, DecodeFailure.UNSUPPORTED)
    MediaFoundationH264Decoder(open.config).use { video ->
        val audio = open.config.audio?.let { MediaFoundationAacStream(it) }
        try {
            VideoDecodeWire.writeOutput(reply, DecodeOutput.Ready)
            var epoch = 0
            while (true) {
                when (val command = VideoDecodeWire.readCommand(input) ?: return) {
                    is DecodeCommand.Open -> throw IOException("A second open")
                    is DecodeCommand.Video -> if (command.epoch == epoch) {
                        for (picture in video.decode(command.avcc, command.ptsUs)) {
                            VideoDecodeWire.writeOutput(reply, DecodeOutput.Frame(epoch, picture.ptsUs, picture.width, picture.height, picture.bgra))
                        }
                    }
                    is DecodeCommand.Audio -> if (command.epoch == epoch) {
                        val pcm = audio?.decode(command.aac) ?: throw IOException("Sound for a video without a sound track")
                        if (pcm.isNotEmpty()) VideoDecodeWire.writeOutput(reply, DecodeOutput.Pcm(epoch, command.ptsUs, pcm))
                    }
                    is DecodeCommand.Reset -> {
                        epoch = command.epoch
                        video.reset()
                        audio?.reset()
                    }
                    is DecodeCommand.Drain -> if (command.epoch == epoch) {
                        for (picture in video.drain()) {
                            VideoDecodeWire.writeOutput(reply, DecodeOutput.Frame(epoch, picture.ptsUs, picture.width, picture.height, picture.bgra))
                        }
                        VideoDecodeWire.writeOutput(reply, DecodeOutput.Drained(epoch))
                    }
                }
            }
        } finally {
            audio?.close()
        }
    }
}
