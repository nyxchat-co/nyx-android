package com.nyx.nyxchat.data.attachments.decode

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import kotlin.system.exitProcess

/**
 * The decode-only entry point of the app's runtime: the child process [ChildImageDecoder] starts for one image. It reads
 * a request and the encoded bytes from standard input, answers on standard output and exits; it opens no file and no
 * socket, and standard error is discarded by its parent.
 */
fun main() {
    val reply = BufferedOutputStream(System.out)
    System.setOut(System.err)
    val input = BufferedInputStream(System.`in`)
    val request = DecodeRequest.readFrom(input)
    if (request == null) {
        ReplyHeader.refusal(DecodeStatus.BAD_REQUEST).writeTo(reply)
        reply.flush()
    } else {
        SkiaDecodeEngine.decode(request, input, reply)
    }
    exitProcess(0)
}
