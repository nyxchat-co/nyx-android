package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.TransferException
import com.nyx.nyxchat.domain.transfer.TransferFailure
import com.nyx.nyxchat.domain.transfer.TransferState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataOutputStream
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.Random
import java.util.zip.CRC32

class TransferLoopbackTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address
    private val allowLoopback = AddressPolicy { it.isLoopbackAddress || AddressPolicy.PrivateLan.allows(it) }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun server(ttl: Long = 5_000, confirm: Long = 5_000) = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = ttl, confirmMillis = confirm)

    private fun client(connectTimeout: Int = 3_000, idle: Int = 5_000) = TransferClient(scope, policy = allowLoopback, connectTimeoutMillis = connectTimeout, idleMillis = idle)

    private fun linkServer() = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 5_000, confirmMillis = 5_000, skipSas = true)

    private fun linkClient(networks: List<LocalNetwork>? = null) = TransferClient(scope, policy = allowLoopback, connectTimeoutMillis = 3_000, idleMillis = 5_000, skipSas = true, networks = networks?.let { { it } })

    private suspend fun TransferServer.waitFor(check: (TransferState) -> Boolean): TransferState = withTimeout(5_000) { state.first(check) }

    private suspend fun TransferClient.waitFor(check: (TransferState) -> Boolean): TransferState = withTimeout(5_000) { state.first(check) }

    private fun failureOf(block: () -> Unit): TransferFailure? = try {
        block()
        null
    } catch (e: TransferException) {
        e.failure
    }

    @Test
    fun streamsFiveMibThroughAndBothSidesShareTheSas() = runBlocking {
        val server = server()
        val client = client()
        val qr = server.open()
        client.connect(qr)
        val newSas = (client.state.value as TransferState.Paired).sas
        val oldSas = (server.waitFor { it is TransferState.Paired } as TransferState.Paired).sas
        assertEquals(oldSas, newSas)
        assertTrue(server.confirmSas(newSas))
        val out = server.awaitChannel()
        val inp = client.awaitChannel()
        assertArrayEquals(out.sessionKey, inp.sessionKey)
        assertEquals(32, out.sessionKey.size)

        val data = ByteArray(5 * 1024 * 1024).also { Random(7).nextBytes(it) }
        val writer = async(Dispatchers.IO) {
            out.stream.use { s -> data.asList().chunked(1 shl 16).forEach { s.write(it.toByteArray()) } }
        }
        val received = async(Dispatchers.IO) { inp.stream.use { it.readBytes() } }
        writer.await()
        val got = withTimeout(10_000) { received.await() }
        assertEquals(data.size, got.size)
        assertEquals(crc(data), crc(got))
        assertEquals(TransferState.Done, server.waitFor { it.isTerminal })
        assertEquals(TransferState.Done, client.waitFor { it.isTerminal })
        client.sendImported()
        assertTrue(server.awaitImported(3_000))
    }

    @Test
    fun inLinkModeTheArchiveFlowsWithNoDigitsShownOrTyped() = runBlocking {
        val server = linkServer()
        val client = linkClient()
        // Nothing waits for digits here, so Paired can be over before connect returns: an unconfined collector sees it
        val digits = mutableListOf<String>()
        val watch = launch(Dispatchers.Unconfined) {
            client.state.collect { if (it is TransferState.Paired) digits += it.sas }
        }
        client.connect(server.open())
        watch.cancel()
        assertEquals(listOf(""), digits)
        val out = server.awaitChannel()
        val inp = client.awaitChannel()
        assertArrayEquals(out.sessionKey, inp.sessionKey)

        val data = ByteArray(100_000).also { Random(3).nextBytes(it) }
        val writer = async(Dispatchers.IO) { out.stream.use { it.write(data) } }
        val received = async(Dispatchers.IO) { inp.stream.use { it.readBytes() } }
        writer.await()

        assertArrayEquals(data, withTimeout(10_000) { received.await() })
        client.sendImported()
        assertTrue(server.awaitImported(3_000))
    }

    @Test
    fun aLinkModeClientAgainstAServerThatWantsDigitsGetsNoArchive() = runBlocking {
        val server = server(confirm = 400)
        val client = linkClient()
        client.connect(server.open())

        assertEquals(TransferState.Failed(TransferFailure.Expired), server.waitFor { it.isTerminal })
        assertTrue(client.waitFor { it.isTerminal } is TransferState.Failed)
    }

    private suspend fun pair(server: TransferServer, client: TransferClient): String {
        client.connect(server.open())
        val sas = (client.state.value as TransferState.Paired).sas
        server.waitFor { it is TransferState.Paired }
        return sas
    }

    @Test
    fun noAckMeansNotImported() = runBlocking {
        val server = server()
        val client = client()
        val sas = pair(server, client)
        assertTrue(server.confirmSas(sas))
        val out = server.awaitChannel()
        client.awaitChannel()
        out.stream.close()
        assertEquals(false, runBlocking { server.awaitImported(300) }) // nothing arrived in time
    }

    @Test
    fun anEarlyConfirmIsIgnored() = runBlocking {
        val server = server()
        val client = client()
        assertEquals(false, server.confirmSas("000000")) // Idle
        val qr = server.open()
        assertEquals(false, server.confirmSas("000000")) // Listening
        client.connect(qr)
        val sas = (client.state.value as TransferState.Paired).sas
        server.waitFor { it is TransferState.Paired }
        assertEquals(false, server.confirmSas(if (sas == "000000") "000001" else "000000"))
        assertTrue(server.confirmSas(sas))
        assertEquals(false, server.confirmSas(sas)) // already decided
        server.cancel()
    }

    @Test
    fun threeWrongEntriesEndTheSession() = runBlocking {
        val server = server()
        val client = client()
        val sas = pair(server, client)
        val wrong = if (sas == "000000") "000001" else "000000"
        assertEquals(false, server.confirmSas(wrong))
        assertEquals(false, server.confirmSas(wrong))
        assertTrue(server.state.value is TransferState.Paired)
        assertEquals(false, server.confirmSas(wrong))
        assertEquals(TransferState.Failed(TransferFailure.SasRejected), server.waitFor { it.isTerminal })
        assertTrue(client.waitFor { it.isTerminal } is TransferState.Failed)
    }

    @Test
    fun silentAndJunkConnectionsDoNotBurnTheCode() = runBlocking {
        val server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 8_000, handshakeMillis = 10_000)
        val qr = server.open()
        val ep = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        val silent = Socket().apply { connect(InetSocketAddress(ep.address, ep.port), 1_000) }
        Socket().use { junk ->
            junk.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            DataOutputStream(junk.getOutputStream()).apply {
                writeInt(1_000_000)
                flush()
            }
        }
        Socket().use { wrongProof ->
            wrongProof.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            DataOutputStream(wrongProof.getOutputStream()).apply {
                writeInt(32)
                write(PairingCrypto.generateKeyPair().publicKey)
                writeInt(32)
                write(ByteArray(32))
                flush()
            }
        }
        val client = client()
        client.connect(qr)
        val sas = (client.state.value as TransferState.Paired).sas
        assertEquals(sas, (server.waitFor { it is TransferState.Paired } as TransferState.Paired).sas)
        assertTrue(server.confirmSas(sas))
        server.awaitChannel()
        client.awaitChannel()
        silent.close()
        server.cancel()
    }

    @Test
    fun theAttemptCapIsEnforced() = runBlocking {
        val server = server()
        val qr = server.open()
        val ep = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        repeat(TransferServer.MAX_ATTEMPTS) {
            Socket().use { s ->
                s.connect(InetSocketAddress(ep.address, ep.port), 1_000)
                DataOutputStream(s.getOutputStream()).apply {
                    writeInt(1_000_000)
                    flush()
                }
                s.soTimeout = 2_000
                s.getInputStream().read()
            }
        }
        // the 33rd attempt, even with the right code, is closed at once
        val client = client()
        // The server closes without reading, so the client's proof meets either the open socket
        // (it pairs, then sees the close) or the reset that follows the close (the write fails).
        // Both are the peer closing on us, and both end in PeerClosed
        try {
            client.connect(qr)
        } catch (e: TransferException) {
            assertEquals(TransferFailure.PeerClosed, e.failure)
        }
        assertEquals(TransferState.Failed(TransferFailure.PeerClosed), client.waitFor { it.isTerminal })
        assertTrue(server.state.value is TransferState.Listening)
        server.cancel()
    }

    @Test
    fun aNewConnectionClosesTheOldestSilentOneInsteadOfBeingRefused() = runBlocking {
        val server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 8_000, handshakeMillis = 10_000)
        val ep = TransferQrPayload.parse(server.open(), System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        val held = List(TransferServer.MAX_CONCURRENT) { Socket().apply { connect(InetSocketAddress(ep.address, ep.port), 1_000) } }
        Thread.sleep(600) // let the server accept the four
        Socket().use { extra ->
            extra.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            Thread.sleep(600)
            held.first().soTimeout = 3_000
            assertEquals(-1, runCatching { held.first().getInputStream().read() }.getOrDefault(-1))
            extra.soTimeout = 500
            assertTrue(runCatching { extra.getInputStream().read() }.exceptionOrNull() is java.net.SocketTimeoutException)
        }
        held.forEach { it.close() }
        server.cancel()
    }

    @Test
    fun `a newcomer closes the oldest connection that sent nothing and leaves one that sent bytes`() = runBlocking {
        val server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 8_000, handshakeMillis = 10_000)
        val ep = TransferQrPayload.parse(server.open(), System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        val held = List(TransferServer.MAX_CONCURRENT) { Socket().apply { connect(InetSocketAddress(ep.address, ep.port), 1_000) } }
        // The first connection has begun its frame: it is the real phone, slow on the wire
        held.first().getOutputStream().apply {
            write(0)
            flush()
        }
        Thread.sleep(600)
        Socket().use { extra ->
            extra.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            Thread.sleep(600)
            held[1].soTimeout = 3_000
            assertEquals(-1, runCatching { held[1].getInputStream().read() }.getOrDefault(-1))
            held.first().soTimeout = 500
            assertTrue(runCatching { held.first().getInputStream().read() }.exceptionOrNull() is java.net.SocketTimeoutException)
        }
        held.forEach { it.close() }
        server.cancel()
    }

    @Test
    fun `a newcomer is closed itself when every connection has sent bytes`() = runBlocking {
        val server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 8_000, handshakeMillis = 10_000)
        val ep = TransferQrPayload.parse(server.open(), System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        val held = List(TransferServer.MAX_CONCURRENT) {
            Socket().apply {
                connect(InetSocketAddress(ep.address, ep.port), 1_000)
                getOutputStream().apply {
                    write(0)
                    flush()
                }
            }
        }
        Thread.sleep(600)
        Socket().use { extra ->
            extra.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            extra.soTimeout = 3_000
            assertEquals(-1, runCatching { extra.getInputStream().read() }.getOrDefault(-1))
        }
        held.forEach {
            it.soTimeout = 300
            assertTrue(runCatching { it.getInputStream().read() }.exceptionOrNull() is java.net.SocketTimeoutException)
        }
        held.forEach { it.close() }
        server.cancel()
    }

    @Test
    fun aListenerThatAnswersWithAnotherKeysTagIsRefused() = runBlocking {
        val oldKeys = PairingCrypto.generateKeyPair()
        val sid = ByteArray(16) { 4 }
        val psk = ByteArray(16) { 5 }
        ServerSocket(0, 1, loopback).use { listener ->
            val qr = TransferQrPayload(listOf(TransferEndpoint(loopback, listener.localPort)), oldKeys.publicKey, sid, psk, System.currentTimeMillis() + 60_000).encode()
            val fake = async(Dispatchers.IO) {
                listener.accept().use { s ->
                    val inp = java.io.DataInputStream(s.getInputStream())
                    ByteArray(inp.readInt()).also { inp.readFully(it) } // pk_new
                    ByteArray(inp.readInt()).also { inp.readFully(it) } // proof
                    val otherKey = PairingCrypto.randomBytes(32)
                    val out = DataOutputStream(s.getOutputStream())
                    val tag = PairingCrypto.confirmTag(otherKey)
                    out.writeInt(tag.size)
                    out.write(tag)
                    out.flush()
                    Thread.sleep(500)
                }
            }
            val client = client()
            client.connect(qr)
            assertEquals(TransferState.Failed(TransferFailure.AuthFailed), client.waitFor { it.isTerminal })
            fake.await()
        }
    }

    @Test
    fun excludedInterfacesAreNotListened() {
        val all = LocalAddresses.ipv4 { emptySet() }
        val names = java.net.NetworkInterface.getNetworkInterfaces().toList().map { it.name }.toSet()
        assertTrue(LocalAddresses.ipv4 { names }.isEmpty())
        assertTrue(LocalAddresses.networks { names }.isEmpty())
        assertTrue(all.none { it.isLoopbackAddress })
    }

    private fun address(text: String) = InetAddress.getByName(text) as Inet4Address

    @Test
    fun aDialNobodyStartedGoesToANetworkThisDeviceIsOnAndNowhereElse() = runBlocking {
        val server = linkServer()
        val qr = server.open()
        val stranger = linkClient(listOf(LocalNetwork(address("192.168.1.20"), 24)))
        assertEquals(TransferFailure.Unreachable, failureOf { runBlocking { stranger.connect(qr) } })
        assertTrue("no packet went out", server.state.value is TransferState.Listening)

        linkClient(listOf(LocalNetwork(address("127.0.0.9"), 24))).connect(qr)
        server.waitFor { it is TransferState.Paired || it is TransferState.Confirmed || it is TransferState.Streaming }
        server.cancel()
    }

    @Test
    fun aNetworkHoldsItsNeighboursAndNoOtherAddress() {
        val table = listOf(
            Triple("192.168.1.20", 24, "192.168.1.7") to true,
            Triple("192.168.1.20", 24, "192.168.2.7") to false,
            Triple("172.20.10.2", 28, "172.20.10.1") to true,
            Triple("172.20.10.2", 28, "172.20.10.17") to false,
            Triple("10.0.0.5", 8, "10.200.0.1") to true,
            Triple("10.0.0.5", 32, "10.0.0.5") to false,
            Triple("10.0.0.5", 0, "192.168.1.7") to false,
        )
        for ((case, near) in table) assertEquals("$case", near, LocalNetwork(address(case.first), case.second).holds(address(case.third)))
    }

    private fun crc(b: ByteArray) = CRC32().also { it.update(b) }.value

    @Test
    fun aSecondConnectionIsRefused() = runBlocking {
        val server = server()
        val qr = server.open()
        val payload = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!
        val ep = payload.addrs.first()
        val first = client()
        first.connect(qr)
        server.waitFor { it is TransferState.Paired }
        val refused = try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ep.address, ep.port), 1_000)
                s.soTimeout = 2_000
                s.getInputStream().read() // closed or reset, never data
            } == -1
        } catch (_: java.io.IOException) {
            true
        }
        assertTrue(refused)
        server.cancel()
    }

    private fun openFailureOf(server: TransferServer): TransferFailure? = try {
        runBlocking { server.open() }
        null
    } catch (e: TransferException) {
        e.failure
    }

    @Test
    fun aCancelWhileTheListenersBindLeavesNoListenerUp() {
        lateinit var server: TransferServer
        // The address check runs inside open(), before the first bind: the cancel lands there
        server = TransferServer(scope, addressSource = { server.cancel().let { listOf(loopback) } }, policy = allowLoopback, ttlMillis = 5_000)

        assertEquals(TransferFailure.Cancelled, openFailureOf(server))

        assertEquals(0, server.openListenerCount())
        assertEquals(TransferState.Failed(TransferFailure.Cancelled), server.state.value)
    }

    @Test
    fun aCancelAfterTheBindsAndBeforeTheQrLeavesNoListenerUp() {
        lateinit var server: TransferServer
        // The clock is read once the listeners are bound, to date the code
        server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 5_000, clock = { server.cancel().let { System.currentTimeMillis() } })

        assertEquals(TransferFailure.Cancelled, openFailureOf(server))

        assertEquals(0, server.openListenerCount())
    }

    @Test
    fun aCancelBetweenTheQrAndTheLaunchOfTheSessionEndsOpenCancelled() {
        lateinit var server: TransferServer
        val dispatches = java.util.concurrent.atomic.AtomicInteger()
        // open() dispatches twice on this dispatcher: its own withContext, then the launch of the session
        val io = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                if (dispatches.incrementAndGet() == 2) server.cancel()
                Dispatchers.IO.dispatch(context, block)
            }
        }
        server = TransferServer(scope, addressSource = { listOf(loopback) }, io = io, policy = allowLoopback, ttlMillis = 5_000)

        assertEquals(TransferFailure.Cancelled, openFailureOf(server))

        assertEquals(0, server.openListenerCount())
    }

    /** Passes the first [passFirst] dispatches to the IO pool and holds the rest until [release]. */
    private class GatedDispatcher(private val passFirst: Int) : kotlinx.coroutines.CoroutineDispatcher() {
        private val dispatches = java.util.concurrent.atomic.AtomicInteger()
        private val held = mutableListOf<Pair<kotlin.coroutines.CoroutineContext, Runnable>>()
        private var released = false

        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
            val hold = synchronized(held) {
                if (released || dispatches.incrementAndGet() <= passFirst) {
                    false
                } else {
                    held += context to block
                    true
                }
            }
            if (!hold) Dispatchers.IO.dispatch(context, block)
        }

        fun release() {
            val now = synchronized(held) {
                released = true
                held.toList().also { held.clear() }
            }
            now.forEach { (context, block) -> Dispatchers.IO.dispatch(context, block) }
        }
    }

    @Test
    fun aSessionCancelledBeforeItsJobStartsStillWipesTheKeyPair() = runBlocking {
        // open() dispatches twice on this dispatcher: its own withContext, then the launch of the session, which is held
        val io = GatedDispatcher(passFirst = 1)
        lateinit var keys: PairingCrypto.KeyPair
        val server = TransferServer(
            scope,
            addressSource = { listOf(loopback) },
            io = io,
            policy = allowLoopback,
            ttlMillis = 5_000,
            keyPairSource = { PairingCrypto.generateKeyPair().also { keys = it } },
        )
        server.open()
        assertTrue(keys.privateKey.any { it != 0.toByte() })

        server.cancel()
        io.release()

        val wiped = withTimeout(5_000) {
            while (keys.privateKey.any { it != 0.toByte() }) kotlinx.coroutines.delay(10)
            true
        }
        assertTrue(wiped)
        assertEquals(0, server.openListenerCount())
    }

    @Test
    fun theSessionJobIsVisibleToEveryThreadThatCancels() {
        val job = TransferServer::class.java.getDeclaredField("job")

        assertTrue(java.lang.reflect.Modifier.isVolatile(job.modifiers))
    }

    @Test
    fun aCancelBeforeTheDialSendsNoProof() = runBlocking {
        ServerSocket(0, 1, loopback).use { listener ->
            val qr = TransferQrPayload(listOf(TransferEndpoint(loopback, listener.localPort)), PairingCrypto.generateKeyPair().publicKey, ByteArray(16) { 4 }, ByteArray(16) { 5 }, System.currentTimeMillis() + 60_000).encode()
            lateinit var client: TransferClient
            // The clock is read once the code is parsed, before the dial: the cancel lands there
            client = TransferClient(scope, policy = allowLoopback, clock = { client.cancel().let { System.currentTimeMillis() } })

            val failure = try {
                client.connect(qr)
                null
            } catch (e: TransferException) {
                e.failure
            }

            assertEquals(TransferFailure.Cancelled, failure)
            assertEquals(TransferState.Failed(TransferFailure.Cancelled), client.state.value)
            // Nothing of a proof reached the listener: no connection, or one that closed with no byte
            listener.soTimeout = 1_000
            val sent = try {
                listener.accept().use {
                    it.soTimeout = 1_000
                    it.getInputStream().read()
                }
            } catch (_: java.net.SocketTimeoutException) {
                -1
            }
            assertEquals(-1, sent)
        }
    }

    @Test
    fun theListenerExpires() = runBlocking {
        val server = server(ttl = 300)
        server.open()
        assertEquals(TransferState.Failed(TransferFailure.Expired), server.waitFor { it.isTerminal })
        assertEquals(TransferFailure.Expired, failureOf { runBlocking { server.awaitChannel() } })
    }

    @Test
    fun anUnconfirmedSasExpires() = runBlocking {
        val server = server(confirm = 300)
        val client = client()
        client.connect(server.open())
        assertEquals(TransferState.Failed(TransferFailure.Expired), server.waitFor { it.isTerminal })
        assertTrue(client.waitFor { it.isTerminal } is TransferState.Failed)
    }

    @Test
    fun rejectingTheSasFailsBothSides() = runBlocking {
        val server = server()
        val client = client()
        client.connect(server.open())
        server.waitFor { it is TransferState.Paired }
        server.rejectSas()
        assertEquals(TransferState.Failed(TransferFailure.SasRejected), server.waitFor { it.isTerminal })
        assertTrue(client.waitFor { it.isTerminal } is TransferState.Failed)
    }

    @Test
    fun theClientSkipsADeadAddressAndPairsOnTheLiveOne() = runBlocking {
        val dead = ServerSocket(0, 1, loopback).use { it.localPort }
        val deadEndpoint = TransferEndpoint(loopback, dead)
        val server = TransferServer(scope, addressSource = { listOf(loopback) }, policy = allowLoopback, ttlMillis = 5_000, advertiseFirst = listOf(deadEndpoint))
        val qr = server.open()
        val parsed = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!
        assertEquals(deadEndpoint, parsed.addrs.first())
        val client = client(connectTimeout = 500)
        client.connect(qr)
        assertTrue(client.state.value is TransferState.Paired)
        assertEquals((server.waitFor { it is TransferState.Paired } as TransferState.Paired).sas, (client.state.value as TransferState.Paired).sas)
        server.cancel()
    }

    @Test
    fun allDeadAddressesAreRefused() = runBlocking {
        val dead = ServerSocket(0, 1, loopback).use { it.localPort }
        val qr = TransferQrPayload(listOf(TransferEndpoint(loopback, dead)), ByteArray(32) { 1 }, ByteArray(16), ByteArray(16), System.currentTimeMillis() + 60_000).encode()
        val client = client(connectTimeout = 500)
        assertEquals(TransferFailure.Refused, failureOf { runBlocking { client.connect(qr) } })
        assertEquals(TransferState.Failed(TransferFailure.Refused), client.state.value)
    }

    @Test
    fun aPublicAddressInTheCodeIsNeverDialled() = runBlocking {
        val publicIp = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)) as Inet4Address
        val qr = TransferQrPayload(listOf(TransferEndpoint(publicIp, 80)), ByteArray(32) { 1 }, ByteArray(16), ByteArray(16), System.currentTimeMillis() + 60_000).encode()
        val client = TransferClient(scope) // production policy
        assertEquals(TransferFailure.InvalidQr, failureOf { runBlocking { client.connect(qr) } })
    }

    @Test
    fun cancellingTheClientClosesTheServerSide() = runBlocking {
        val server = server()
        val client = client()
        client.connect(server.open())
        server.waitFor { it is TransferState.Paired }
        client.cancel()
        assertEquals(TransferState.Failed(TransferFailure.Cancelled), client.state.value)
        assertEquals(TransferState.Failed(TransferFailure.PeerClosed), server.waitFor { it.isTerminal })
    }

    @Test
    fun cancellingTheServerClosesTheClientSide() = runBlocking {
        val server = server()
        val client = client()
        client.connect(server.open())
        server.waitFor { it is TransferState.Paired }
        server.cancel()
        assertEquals(TransferState.Failed(TransferFailure.Cancelled), server.state.value)
        assertTrue(client.waitFor { it.isTerminal } is TransferState.Failed)
    }

    @Test
    fun cancellingMidStreamEndsTheWriter() = runBlocking {
        val server = server()
        val client = client()
        client.connect(server.open())
        server.waitFor { it is TransferState.Paired }
        server.confirmSas((client.state.value as? TransferState.Paired)?.sas ?: "000000")
        val out = server.awaitChannel()
        val inp = client.awaitChannel()
        client.cancel()
        val chunk = ByteArray(1 shl 16)
        val failed = try {
            repeat(2_000) { out.stream.write(chunk) }
            false
        } catch (_: java.io.IOException) {
            true
        }
        assertTrue(failed)
        assertTrue(server.waitFor { it.isTerminal } is TransferState.Failed)
        inp.stream.close()
    }

    @Test
    fun anOversizedHandshakeFrameIsRefused() = runBlocking {
        val server = server()
        val ep = TransferQrPayload.parse(server.open(), System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        Socket().use { s ->
            s.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            DataOutputStream(s.getOutputStream()).apply {
                writeInt(1_000_000)
                flush()
            }
            s.soTimeout = 3_000
            assertEquals(-1, runCatching { s.getInputStream().read() }.getOrDefault(-1)) // nothing sent back
        }
        assertTrue(server.state.value is TransferState.Listening) // the code is not burned
        server.cancel()
    }

    @Test
    fun aWrongPskIsRefusedBeforeAnythingIsSent() = runBlocking {
        val server = server()
        val qr = server.open()
        val ep = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!.addrs.first()
        val keys = PairingCrypto.generateKeyPair()
        Socket().use { s ->
            s.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            val out = DataOutputStream(s.getOutputStream())
            out.writeInt(32)
            out.write(keys.publicKey)
            out.writeInt(32)
            out.write(PairingCrypto.proof(ByteArray(16) { 5 }, PairingCrypto.transcript(qr.toByteArray(), keys.publicKey)))
            out.flush()
            s.soTimeout = 3_000
            assertEquals(-1, runCatching { s.getInputStream().read() }.getOrDefault(-1))
        }
        assertTrue(server.state.value is TransferState.Listening) // the code is not burned
        server.cancel()
    }

    @Test
    fun aManInTheMiddleThatRelaysIsCaughtByTheConfirmation() = runBlocking {
        // The attacker holds the real QR (it leaked) and so passes the proof, but pairs with the old
        // phone using its own key; the new phone is shown a different key and refuses the tag.
        val server = server()
        val qr = server.open()
        val payload = TransferQrPayload.parse(qr, System.currentTimeMillis(), allowLoopback)!!
        val ep = payload.addrs.first()
        val mitm = PairingCrypto.generateKeyPair()
        Socket().use { s ->
            s.connect(InetSocketAddress(ep.address, ep.port), 1_000)
            val out = DataOutputStream(s.getOutputStream())
            out.writeInt(32)
            out.write(mitm.publicKey)
            out.writeInt(32)
            out.write(PairingCrypto.proof(payload.psk, PairingCrypto.transcript(qr.toByteArray(), mitm.publicKey)))
            out.flush()
            val paired = server.waitFor { it is TransferState.Paired } as TransferState.Paired
            val attackerKey = PairingCrypto.deriveSessionKey(mitm.privateKey, payload.pk, payload.sid, PairingCrypto.transcript(qr.toByteArray(), mitm.publicKey))
            assertEquals(PairingCrypto.sas(attackerKey), paired.sas)
        }
        server.cancel()
    }

    @Test
    fun serverIsSingleUse() = runBlocking {
        val server = server()
        server.open()
        try {
            server.open()
            fail("expected IllegalStateException")
        } catch (_: IllegalStateException) {
        }
        server.cancel()
    }

    @Test
    fun aDialThatEndsTheSameWayOnEveryAddressSaysWhatIsWrongAndAnyOtherIsUnreachable() = runBlocking {
        val blocked = { NoRouteToHostException("No route to host") }
        val silent = { SocketTimeoutException("Connect timed out") }
        val refused = { ConnectException("Connection refused") }
        val refusedOnAndroid = { ConnectException("failed to connect to /192.168.1.2 (port 9) after 3000ms: isConnected failed: ECONNREFUSED (Connection refused)") }
        val noNetworkOnAndroid = { ConnectException("failed to connect to /192.168.1.2 (port 9) after 3000ms: connect failed: ENETUNREACH (Network is unreachable)") }
        for ((ends, failure) in listOf(
            listOf(blocked, blocked) to TransferFailure.Blocked,
            listOf(refused, refusedOnAndroid) to TransferFailure.Refused,
            listOf(blocked, silent) to TransferFailure.Unreachable,
            listOf(refused, silent) to TransferFailure.Unreachable,
            listOf(refused, blocked) to TransferFailure.Unreachable,
            listOf(silent, silent) to TransferFailure.Unreachable,
            listOf(noNetworkOnAndroid, noNetworkOnAndroid) to TransferFailure.Unreachable,
        )) {
            val qr = TransferQrPayload(ends.map { TransferEndpoint(loopback, 9) }, ByteArray(32) { 1 }, ByteArray(16), ByteArray(16), System.currentTimeMillis() + 60_000).encode()
            val left = ArrayDeque(ends)
            val client = TransferClient(scope, policy = allowLoopback, sockets = {
                object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) = throw left.removeFirst()()
                }
            })

            assertEquals(failure, failureOf { runBlocking { client.connect(qr) } })
            assertTrue(left.isEmpty())
        }
    }
}
