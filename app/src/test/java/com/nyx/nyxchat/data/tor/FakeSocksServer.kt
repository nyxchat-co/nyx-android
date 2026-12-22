package com.nyx.nyxchat.data.tor

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A SOCKS5 proxy on loopback for tests, with the rules of navia-tor's port (2.4.0): only the
 * username/password method (RFC 1929) with [secret] as the password and a username of at least one
 * byte, CONNECT only, and the target as the client sent it (`ATYP` 3, a name) is recorded as
 * [Request] before it is answered. SOCKS4, a greeting without the username/password method and a
 * login that is wrong are refused before any request is read, as navia-tor does. With an [origin]
 * the proxy then tunnels to that local port; without one it answers "host unreachable", as
 * navia-tor does while Tor is not ready.
 */
internal class FakeSocksServer(private val origin: Int? = null, private val secret: String = SECRET) : Closeable {

    /** A CONNECT as received: the address type byte, the target name or address, and the port. */
    data class Request(val addressType: Int, val host: String, val port: Int)

    /** A login as received: the username, and whether the password was the secret. */
    data class Login(val username: String, val accepted: Boolean)

    private val server = ServerSocket(0, 50, LOOPBACK_V4)
    val requests = CopyOnWriteArrayList<Request>()
    val logins = CopyOnWriteArrayList<Login>()
    val port: Int get() = server.localPort
    private val refusals = AtomicInteger()

    /** Answers "host unreachable" to the next [count] CONNECTs, then goes on as before. */
    fun refuseNext(count: Int) = refusals.set(count)

    private val acceptor = thread(isDaemon = true, name = "fake-socks") {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: IOException) {
                return@thread
            }
            thread(isDaemon = true) { serve(client) }
        }
    }

    private fun serve(client: Socket) {
        client.use {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            if (input.readUnsignedByte() != 5) return
            val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
            if (METHOD_USER_PASSWORD !in methods) {
                output.write(byteArrayOf(5, NO_ACCEPTABLE_METHOD))
                return
            }
            output.write(byteArrayOf(5, METHOD_USER_PASSWORD))
            if (input.readUnsignedByte() != 1) return
            val username = String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.UTF_8)
            val password = String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.UTF_8)
            val accepted = username.isNotEmpty() && password == secret
            logins += Login(username, accepted)
            output.write(byteArrayOf(1, if (accepted) 0 else 1))
            if (!accepted) return
            input.readUnsignedByte() // version
            val command = input.readUnsignedByte()
            input.readUnsignedByte() // reserved
            val type = input.readUnsignedByte()
            val host = when (type) {
                3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.US_ASCII)
                1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
                4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
                else -> return
            }
            val port = input.readUnsignedShort()
            requests += Request(type, host, port)
            if (command != 1 || origin == null || refusals.getAndUpdate { maxOf(it - 1, 0) } > 0) {
                output.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
                return
            }
            val upstream = Socket(LOOPBACK_V4, origin)
            upstream.use {
                output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                val toOrigin = thread(isDaemon = true) {
                    try {
                        client.getInputStream().copyTo(upstream.getOutputStream())
                    } catch (_: IOException) {
                    }
                    // The client hung up: end the other direction too
                    upstream.close()
                }
                try {
                    upstream.getInputStream().copyTo(output)
                } catch (_: IOException) {
                }
                toOrigin.join(1000)
            }
        }
    }

    companion object {
        /** The password every port of a session wants: 64 lowercase hex characters, as navia-tor's. */
        const val SECRET = "5ec12e7f0a9b3d84c6e1f2a7b0d9c8e3415a6f7b8c9d0e1f2a3b4c5d6e7f8091"
        private const val METHOD_USER_PASSWORD: Byte = 2
        private const val NO_ACCEPTABLE_METHOD: Byte = -1

        /** The address navia-tor binds, as a literal: `getLoopbackAddress()` is `::1` on Android. */
        val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }

    override fun close() {
        server.close()
        acceptor.join(1000)
    }
}
