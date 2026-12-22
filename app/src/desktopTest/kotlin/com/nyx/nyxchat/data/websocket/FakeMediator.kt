package com.nyx.nyxchat.data.websocket

import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread

/**
 * A mediator on a loopback port that speaks just enough of RFC 6455: it upgrades one connection, sends [hello] as the
 * first frame and keeps the first text frame the client sends back.
 */
class FakeMediator(private val hello: String) : Closeable {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    val firstFrame = CompletableFuture<String>()

    init {
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    upgrade(input, socket.getOutputStream())
                    writeText(socket.getOutputStream(), hello)
                    firstFrame.complete(readText(DataInputStream(input)))
                    input.read()
                }
            }.onFailure(firstFrame::completeExceptionally)
        }
    }

    override fun close() = server.close()

    private fun upgrade(input: InputStream, output: OutputStream) {
        val request = StringBuilder()
        while (!request.endsWith("\r\n\r\n")) request.append(input.read().also { check(it >= 0) }.toChar())
        val key = Regex("Sec-WebSocket-Key: (.+)\r\n", RegexOption.IGNORE_CASE).find(request)!!.groupValues[1].trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray()))
        output.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        output.flush()
    }

    private fun writeText(output: OutputStream, text: String) {
        val payload = text.toByteArray()
        val header = if (payload.size < 126) {
            byteArrayOf(0x81.toByte(), payload.size.toByte())
        } else {
            byteArrayOf(0x81.toByte(), 126, (payload.size shr 8).toByte(), payload.size.toByte())
        }
        output.write(header + payload)
        output.flush()
    }

    private fun readText(input: DataInputStream): String {
        input.readByte()
        val lengthByte = input.readUnsignedByte() and 0x7f
        val length = when (lengthByte) {
            126 -> input.readUnsignedShort()
            127 -> input.readLong().toInt()
            else -> lengthByte
        }
        val mask = ByteArray(4).also(input::readFully)
        val payload = ByteArray(length).also(input::readFully)
        return String(ByteArray(length) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() })
    }

    private companion object {
        const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }
}

/** A SOCKS5 proxy on a loopback port that forwards to [target], the way Tor's does to an onion service, and remembers the host the client asked for. */
class FakeSocksProxy(private val target: Int) : Closeable {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    val requestedHost = CompletableFuture<String>()

    init {
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val output = client.getOutputStream()
                    input.readByte()
                    ByteArray(input.readUnsignedByte()).also(input::readFully)
                    output.write(byteArrayOf(5, 0))
                    input.readFully(ByteArray(3))
                    check(input.readUnsignedByte() == DOMAIN)
                    requestedHost.complete(String(ByteArray(input.readUnsignedByte()).also(input::readFully)))
                    input.readUnsignedShort()
                    output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    output.flush()
                    Socket(InetAddress.getLoopbackAddress(), target).use { upstream ->
                        val back = thread(isDaemon = true) { runCatching { upstream.getInputStream().copyTo(output) } }
                        runCatching { input.copyTo(upstream.getOutputStream()) }
                        back.join(JOIN_MS)
                    }
                }
            }.onFailure(requestedHost::completeExceptionally)
        }
    }

    override fun close() = server.close()

    private companion object {
        const val DOMAIN = 3
        const val JOIN_MS = 500L
    }
}
