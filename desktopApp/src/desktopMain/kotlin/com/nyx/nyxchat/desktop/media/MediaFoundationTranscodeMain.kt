package com.nyx.nyxchat.desktop.media

import java.io.File
import kotlin.system.exitProcess

/**
 * The entry point of the child that reads or sends a video on Windows, in an AppContainer ([MediaFoundationTranscode]); the first
 * argument says what for, and the answer is the one line it prints:
 * - `check`: `<1 or 0> <1 or 0>` for the H.264 decoder and encoder this Windows has;
 * - `probe <file>`: `<width> <height> <turn> <milliseconds>` of the video, and exit 3 for a high dynamic range one;
 * - `transcode <file> <output name> <width> <height> <bit rate>`: writes the output name in the work folder, and the size is the
 *   coded one, with the turn in the file's header.
 * Any failure is an exit code other than 0, with nothing said.
 */
fun main(args: Array<String>) {
    val status = try {
        when (args.firstOrNull()) {
            "check" -> {
                val (decoder, encoder) = MediaFoundationTranscode.codecs()
                println("${if (decoder) 1 else 0} ${if (encoder) 1 else 0}")
                0
            }
            "probe" -> {
                val probe = MediaFoundationTranscode.probe(args[1])
                if (probe.hdr) {
                    HDR
                } else {
                    println("${probe.width} ${probe.height} ${probe.rotation} ${probe.durationMs}")
                    0
                }
            }
            "transcode" -> {
                MediaFoundationTranscode.transcode(args[1], File(args[2]).absolutePath, args[3].toInt(), args[4].toInt(), args[5].toInt())
                0
            }
            else -> FAILED
        }
    } catch (e: Exception) {
        FAILED
    } catch (e: LinkageError) {
        FAILED
    }
    System.out.flush()
    exitProcess(status)
}

private const val FAILED = 2
private const val HDR = 3
