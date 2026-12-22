package com.nyx.nyxchat.data.ratchet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The adversarial cases of the pairwise ratchet over the same two app instances and
 * fake mediator as [RatchetDesyncTest]: a frame an attacker or a faulty peer can post, and what the
 * receiving device does with it. What it must not do is store a message, replace a session, or send
 * anything the frame chose.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetAdversarialTest {

    private companion object {
        const val TYPE_CHAT = "https://example.org/protocols/basic/1.0/message"
        const val MINUTE_MS = 60_000L
        const val FLOOD = 40
        const val INIT_FLOOD = 20
        const val HISTORY = 30
    }

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    private fun TestScope.network() = networks.open(this)

    /** The `init` [envelope] (as [RatchetService.buildInit] returns it) as a frame from [from] to [to] with [createdSeconds] as its outer time. */
    private fun RatchetNetwork.initFrame(from: String, to: String, envelope: String, createdSeconds: Long): WireFrame {
        val json = JSONObject(envelope)
        return WireFrame(json.getString("id"), from, to, RatchetWire.TYPE_INIT, json.getJSONObject("body").toString(), createdSeconds, clock.nowMs)
    }

    private fun framesOf(net: RatchetNetwork, type: String) = net.mediator.posted.count { it.type == type }

    // replay

    @Test
    fun `a ratchet frame delivered again, or wrapped again, is stored once and answered with nothing`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.alice.send(chat.chatA, ALICE, "once")
        net.settle()
        val frame = net.mediator.postedTo(BOB, RatchetWire.TYPE_MSG).last()
        val posted = net.mediator.posted.size
        val inits = framesOf(net, RatchetWire.TYPE_INIT)
        val acked = chat.bob.acked.size

        // The mediator's redelivery of the stored frame: the same digest, so the journal answers and nothing is decrypted
        chat.bob.deliver(frame)
        // The same ciphertext in a new outer frame, which has a digest of its own: its key is spent, so the engine refuses it
        chat.bob.deliver(WireFrame("rewrapped", frame.from, frame.to, frame.type, frame.body, frame.createdTimeSeconds, frame.receivedAtMs))
        net.settle()

        assertEquals(listOf("hi", "once"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(posted, net.mediator.posted.size)
        assertEquals(inits, framesOf(net, RatchetWire.TYPE_INIT))
        assertEquals(0, chat.bob.journalRows("PENDING"))
        // Both deliveries were settled with the mediator, none left to come again
        assertEquals(acked + 2, chat.bob.acked.size)
    }

    @Test
    fun `an init replayed after it was taken changes no session and sends nothing, and the pair keeps talking`() = runTest {
        val net = network()
        val chat = net.chatting()
        net.tick(60)
        chat.alice.service.requestReset(ALICE, BOB, InitReason.FAILED)
        net.settle()
        val init = net.mediator.postedTo(BOB, RatchetWire.TYPE_INIT).last()
        chat.alice.send(chat.chatA, ALICE, "after the reset")
        net.settle()
        val posted = net.mediator.posted.size
        val sessions = chat.bob.sessionCount(BOB, ALICE)

        // The same frame again, and a copy with another id and digest but the same outer time: the time is not newer than the last init taken
        chat.bob.deliver(init)
        chat.bob.deliver(WireFrame("replayed-init", init.from, init.to, init.type, init.body, init.createdTimeSeconds, init.receivedAtMs))
        net.settle()

        assertEquals(posted, net.mediator.posted.size)
        assertEquals(sessions, chat.bob.sessionCount(BOB, ALICE))
        chat.alice.send(chat.chatA, ALICE, "still works")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "and back")
        net.settle()
        assertEquals(listOf("hi", "after the reset", "still works"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("and back"), chat.alice.textsFrom(chat.chatA, BOB))
    }

    @Test
    fun `a frame sealed before a reset that reaches the device after it is dropped quietly, and the resend delivers the message`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.online = false
        chat.bob.disconnect()
        chat.alice.send(chat.chatA, ALICE, "lost")
        net.settle()
        val old = net.mediator.take(setOf(BOB))
        assertEquals(1, old.size)

        // Ten seconds on, a reset: the session the frame was sealed for is gone when it arrives
        net.tick(10)
        chat.alice.service.requestReset(ALICE, BOB, InitReason.FAILED)
        net.settle()
        val newer = net.mediator.take(setOf(BOB))
        val inits = framesOf(net, RatchetWire.TYPE_INIT)
        chat.bob.online = true
        chat.bob.connect()
        newer.forEach { chat.bob.deliver(it) }
        old.forEach { chat.bob.deliver(it) }
        net.settle()

        // The old frame was dropped as stale: it asked for no second reset, and showed nothing of itself
        assertEquals(inits, framesOf(net, RatchetWire.TYPE_INIT))
        assertEquals(listOf("hi", "lost"), chat.bob.textsFrom(chat.chatB, ALICE))
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals("DELIVERED", chat.alice.allMessages().first { it.content == "lost" }.status)
        assertEquals(0, chat.bob.journalRows("PENDING"))
    }

    // init from the wrong sender or time

    @Test
    fun `an init from a DID that is no peer of ours is refused with no session, no record and no frame to the sender`() = runTest {
        val net = network()
        val chat = net.chatting()
        val mallory = net.peer("mallory", MALLORY)
        val envelope = checkNotNull(mallory.service.buildInit(MALLORY, BOB, InitReason.NEW))
        val posted = net.mediator.posted.size

        net.inject(net.initFrame(MALLORY, BOB, envelope, net.clock.seconds))
        net.settle()

        assertEquals(0, chat.bob.sessionCount(BOB, MALLORY))
        assertNull(chat.bob.database.ratchetDao().getPeer(BOB, MALLORY))
        assertEquals(emptyList<WireFrame>(), net.mediator.postedTo(MALLORY))
        assertEquals(posted + 1, net.mediator.posted.size)
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
    }

    @Test
    fun `an init for a group DID from a non-member is held and never applied once its ten minutes are over`() = runTest {
        val net = network()
        val group = net.grouped(GA, GB)
        val a = group.getValue(GA)
        val stranger = net.peer("stranger", GD)
        val envelope = checkNotNull(stranger.service.buildInit(GD, GA, InitReason.NEW))

        net.inject(net.initFrame(GD, GA, envelope, net.clock.seconds))
        net.settle()
        assertEquals(0, a.sessionCount(GA, GD))

        // The roster that names it arrives too late
        net.clock.advance(11 * MINUTE_MS)
        a.addMember(GROUP, GD, GB)
        a.sealer.peersAdded(GA, listOf(GD))
        net.settle()
        assertEquals(0, a.sessionCount(GA, GD))
    }

    @Test
    fun `an init whose outer time is older than the last one taken is refused, and the newer one stands`() = runTest {
        val net = network()
        val chat = net.chatting()
        // The clock stands still in a test, and the sessions are told apart by time: move it past the first ones
        net.tick(5)
        val first = checkNotNull(chat.alice.service.buildInit(ALICE, BOB, InitReason.RESTORED))
        val second = checkNotNull(chat.alice.service.buildInit(ALICE, BOB, InitReason.RESTORED))
        val now = net.clock.seconds
        val posted = net.mediator.posted.size

        net.inject(net.initFrame(ALICE, BOB, second, now + 20))
        net.inject(net.initFrame(ALICE, BOB, first, now + 10))
        net.settle()

        // One session made, one hello sent: the older init did nothing
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(1, net.mediator.posted.drop(posted).count { it.from == BOB && it.type == RatchetWire.TYPE_MSG })
        chat.alice.send(chat.chatA, ALICE, "one")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        assertEquals(listOf("hi", "one"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two"), chat.alice.textsFrom(chat.chatA, BOB))
    }

    // downgrade and forgery

    @Test
    fun `a bare chat message from a known peer is ACKed and dropped, with nothing stored and nothing answered`() = runTest {
        val net = network()
        val chat = net.chatting()
        val posted = net.mediator.posted.size
        val acked = chat.bob.acked.size
        val handled = chat.bob.handled.size

        net.inject(WireFrame("downgrade-1", ALICE, BOB, TYPE_CHAT, "no ratchet here", net.clock.seconds, net.clock.nowMs))
        net.settle()

        assertEquals(listOf("hi"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(handled, chat.bob.handled.size)
        assertEquals(acked + 1, chat.bob.acked.size)
        assertEquals(posted + 1, net.mediator.posted.size)
        assertEquals(0, chat.bob.journalRows("PENDING"))
    }

    @Test
    fun `a pre-key message under another identity key than the pinned one is refused without a reset, and a real message still arrives`() = runTest {
        val net = network()
        val chat = net.chatting()
        val bundle = chat.bob.service.mintBundle(BOB)
        val otk = bundle.otk.joinToString("") { "%02x".format(it) }
        val wrongIk = ByteArray(32) { 7 }.joinToString("") { "%02x".format(it) }
        val inner = RatchetWire.innerBytes(java.util.UUID.randomUUID().toString(), TYPE_CHAT, "forged", net.clock.nowMs)
        val ct = "PK|forged-session|$wrongIk|$otk|0|".toByteArray() + inner
        val posted = net.mediator.posted.size
        val sessions = chat.bob.sessionCount(BOB, ALICE)

        net.inject(WireFrame("forged-1", ALICE, BOB, RatchetWire.TYPE_MSG, RatchetWire.outerBody(ct), net.clock.seconds, net.clock.nowMs))
        net.settle()

        assertEquals(listOf("hi"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(sessions, chat.bob.sessionCount(BOB, ALICE))
        assertEquals(posted + 1, net.mediator.posted.size)
        chat.alice.send(chat.chatA, ALICE, "real")
        net.settle()
        assertEquals(listOf("hi", "real"), chat.bob.textsFrom(chat.chatB, ALICE))
    }

    @Test
    fun `a group member who reuses another sender's message id stores its own message and costs the other none`() = runTest {
        val net = network()
        val group = net.grouped(GA, GB, GC)
        val a = group.getValue(GA)
        val b = group.getValue(GB)
        val c = group.getValue(GC)
        val id = "0b9c9d6e-5f1a-4a53-9a0e-1b0e6c1d2f3a"

        // C is first with the id B is about to use
        c.send(GROUP, GC, "from C", id = id)
        net.settle()
        b.send(GROUP, GB, "from B", id = id)
        net.settle()

        for (device in listOf(a, c)) {
            assertEquals(listOf("from B"), device.textsFrom(GROUP, GB))
        }
        assertEquals(listOf("from C"), a.textsFrom(GROUP, GC))
        assertEquals(listOf("from C"), b.textsFrom(GROUP, GC))
        assertEquals(listOf("from C"), c.textsFrom(GROUP, GC))
        assertEquals(listOf("from B"), b.textsFrom(GROUP, GB))
        assertTrue(listOf(a, b, c).all { it.journalRows("PENDING") == 0 })
    }

    // flood

    @Test
    fun `a flood of frames the device cannot open is answered with one init in ten minutes, and the resend then delivers them all`() = runTest {
        val net = network()
        val chat = net.chatting()
        // Bob's state is lost: every frame of Alice's is now unopenable
        chat.bob.database.ratchetDao().deleteSessionsOf(BOB, ALICE)
        net.tick(60)
        val inits = framesOf(net, RatchetWire.TYPE_INIT)

        val sent = (1..FLOOD).map { chat.alice.send(chat.chatA, ALICE, "m$it") }
        net.settle()

        assertEquals(inits + 1, framesOf(net, RatchetWire.TYPE_INIT))
        assertEquals(listOf("hi") + (1..FLOOD).map { "m$it" }, chat.bob.textsFrom(chat.chatB, ALICE))
        chat.bob.releaseReceipts(chat.chatB, ALICE)
        assertEquals(FLOOD, sent.count { chat.alice.statusOf(ALICE, it.id) == "DELIVERED" })

        // Ten minutes on, the same loss is answered again, and not before
        chat.bob.database.ratchetDao().deleteSessionsOf(BOB, ALICE)
        net.clock.advance(11 * MINUTE_MS)
        chat.alice.send(chat.chatA, ALICE, "later")
        net.settle()
        assertEquals(inits + 2, framesOf(net, RatchetWire.TYPE_INIT))
        assertEquals("later", chat.bob.textsFrom(chat.chatB, ALICE).last())
    }

    @Test
    fun `an init sent in the last ten minutes is not sent again, but a restored one is`() = runTest {
        val net = network()
        val chat = net.chatting()
        val service = chat.alice.service

        assertTrue(service.buildInit(ALICE, BOB, InitReason.FAILED) != null)
        assertNull(service.buildInit(ALICE, BOB, InitReason.FAILED))
        assertNull(service.buildInit(ALICE, BOB, InitReason.NEW))
        assertTrue(service.buildInit(ALICE, BOB, InitReason.RESTORED) != null)
        net.clock.advance(11 * MINUTE_MS)
        assertTrue(service.buildInit(ALICE, BOB, InitReason.FAILED) != null)
    }

    @Test
    fun `of inits that each carry a newer time only the first is taken and answered, and the pair keeps talking`() = runTest {
        val net = network()
        val chat = net.chatting()
        net.tick(5)
        val now = net.clock.seconds
        val posted = net.mediator.posted.size

        repeat(INIT_FLOOD) {
            val envelope = checkNotNull(chat.alice.service.buildInit(ALICE, BOB, InitReason.RESTORED))
            net.inject(net.initFrame(ALICE, BOB, envelope, now + it))
        }
        net.settle()

        // Bob takes one init from a peer in ten minutes: the first replaced his session and was answered with a
        // hello, the rest were refused and cost nothing.
        val answers = net.mediator.posted.drop(posted).count { it.from == BOB && it.type == RatchetWire.TYPE_MSG }
        assertEquals(1, answers)
        assertEquals(1, chat.bob.sessionCount(BOB, ALICE))
        chat.alice.send(chat.chatA, ALICE, "one")
        net.settle()
        chat.bob.send(chat.chatB, BOB, "two")
        net.settle()
        assertEquals(listOf("hi", "one"), chat.bob.textsFrom(chat.chatB, ALICE))
        assertEquals(listOf("two"), chat.alice.textsFrom(chat.chatA, BOB))
    }

    @Test
    fun `a flood of restored inits that ask for everything costs one resend, not one each`() = runTest {
        val net = network()
        val chat = net.chatting()
        // Bob has sent Alice a month of delivered messages: what a `have_until` of zero asks him to send again
        repeat(HISTORY) { chat.bob.send(chat.chatB, BOB, "m$it") }
        net.settle()
        net.tick(5)
        val now = net.clock.seconds
        val posted = net.mediator.posted.size

        repeat(INIT_FLOOD) {
            val envelope = checkNotNull(chat.alice.service.buildInit(ALICE, BOB, InitReason.RESTORED, haveUntil = 0L))
            net.inject(net.initFrame(ALICE, BOB, envelope, now + it))
        }
        // Each arrives while Bob is still at the one before, so none sees the ten minutes pass; then he is left to wait them out
        for (init in net.mediator.take(setOf(BOB))) chat.bob.deliver(init, waitForTimers = false)
        net.settle()

        // Only the first init is taken: it gets its hello and the history goes once, where taking each it went once per init
        val frames = net.mediator.posted.drop(posted).count { it.from == BOB && it.type == RatchetWire.TYPE_MSG }
        assertEquals(1 + HISTORY, frames)
        assertTrue(frames < INIT_FLOOD * (HISTORY + 1))
        assertNull("nothing is left owed", chat.bob.service.owedOf(BOB, ALICE))
        // Alice stores each message once
        assertEquals((0 until HISTORY).map { "m$it" }, chat.alice.textsFrom(chat.chatA, BOB))
    }
}
