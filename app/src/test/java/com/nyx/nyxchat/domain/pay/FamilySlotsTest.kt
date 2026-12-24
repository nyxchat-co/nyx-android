package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FamilySlotsTest {
    private class Store(val codes: MutableList<String> = mutableListOf()) : SlotCodeStore {
        override suspend fun all() = codes.toList()
        override suspend fun add(code: String) {
            codes += code
        }
        override suspend fun remove(code: String) {
            codes -= code
        }
        override suspend fun clear() {
            codes.clear()
        }
        override var acceptedMark: String? = null
    }

    private class Transport(var reply: SlotsReply = SlotsReply.OK) : SlotsTransport {
        val sent = mutableListOf<Pair<Credential, List<String>>>()
        var held: List<String>? = null
        override suspend fun others(purchase: Credential, hashes: List<String>) = held?.count { FamilySlots.hashHex(it) !in hashes }
        override suspend fun replace(purchase: Credential, hashes: List<String>): SlotsReply {
            sent += purchase to hashes
            return reply
        }
    }

    private val store = Store()
    private val transport = Transport()
    private val play = FakePlayStore(listOf(held("nyx_family")))
    private var next = 0
    private val slots = FamilySlots(store, transport, play) { "code-${next++}" }

    @Test
    fun `a new code is kept once the issuer took the set with its hash`() = runTest {
        val result = slots.add(confirmed = true)

        assertEquals(listOf("code-0"), (result as SlotsResult.Done).codes)
        val (credential, hashes) = transport.sent.single()
        assertEquals("play", credential.kind)
        assertEquals(listOf(FamilySlots.hashHex("code-0")), hashes)
        assertEquals(64, hashes.single().length)
    }

    @Test
    fun `the first code here is asked about, unless the issuer is known to hold none`() = runTest {
        assertEquals(SlotsResult.Unconfirmed, slots.add())
        assertTrue(transport.sent.isEmpty())

        play.boughtFirstFamily = true
        assertEquals(SlotsResult.Done(listOf("code-0")), slots.add())
        assertEquals("a code kept here", SlotsResult.Done(listOf("code-0", "code-1")), slots.add())

        store.clear()
        assertEquals("the codes were lost here", SlotsResult.Unconfirmed, slots.add())
        slots.reset()
        assertEquals("the empty set was sent from here", SlotsResult.Done(listOf("code-2")), slots.add())
    }

    @Test
    fun `the codes the issuer holds decide over what this phone remembers`() = runTest {
        slots.add(confirmed = true)
        transport.held = listOf("code-0", "of another phone")
        assertFalse("an old phone, and another one made a code since", slots.knowsAll())
        assertEquals(SlotsResult.Unconfirmed, slots.add())

        transport.held = listOf("of another phone")
        assertEquals("the same number, but not the same code", SlotsResult.Unconfirmed, slots.add())

        transport.held = listOf("code-0")
        assertEquals(SlotsResult.Done(listOf("code-0", "code-1")), slots.add())

        store.clear()
        transport.held = emptyList()
        assertEquals("nothing to cancel", SlotsResult.Done(listOf("code-2")), slots.add())
    }

    @Test
    fun `a count that does not come leaves the decision to what this phone remembers`() = runTest {
        val silent = object : SlotsTransport by transport {
            override suspend fun others(purchase: Credential, hashes: List<String>): Int? = awaitCancellation()
        }
        val slots = FamilySlots(store, silent, play) { "code" }
        assertFalse(slots.knowsAll())

        slots.add(confirmed = true)
        assertTrue(slots.knowsAll())
    }

    @Test
    fun `a restored list is not known to be whole until the issuer took a set from here`() = runTest {
        store.codes += "restored"
        play.boughtFirstFamily = true

        assertFalse(slots.knowsAll())
        assertEquals(SlotsResult.Unconfirmed, slots.add())
        assertTrue(transport.sent.isEmpty())

        slots.remove("restored")
        assertTrue(slots.knowsAll())
        assertEquals(SlotsResult.Done(listOf("code-0")), slots.add())

        store.codes[0] = "from an older backup"
        assertFalse("a restore over a list the issuer took", slots.knowsAll())
    }

    @Test
    fun `two adds at once keep both codes`() = runTest {
        val sizes = mutableListOf<Int>()
        val slow = SlotsTransport { _, hashes ->
            delay(100)
            sizes += hashes.size
            SlotsReply.OK
        }
        val slots = FamilySlots(store, slow, play) { "code-${next++}" }

        repeat(2) { launch { slots.add(confirmed = true) } }
        advanceUntilIdle()

        assertEquals(listOf(1, 2), sizes)
        assertEquals(listOf("code-0", "code-1"), store.codes)
    }

    @Test
    fun `the hash is the lowercase hex of the SHA-256 of the code`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", FamilySlots.hashHex("abc"))
    }

    @Test
    fun `a refused set keeps no code`() = runTest {
        transport.reply = SlotsReply.UNREACHABLE

        assertEquals(SlotsResult.Failed, slots.add(confirmed = true))
        assertEquals(emptyList<String>(), store.codes)
    }

    @Test
    fun `the fifth code is refused before anything is sent`() = runTest {
        repeat(FamilySlots.MAX_SLOTS) { slots.add(confirmed = true) }
        transport.sent.clear()

        assertEquals(SlotsResult.Full, slots.add(confirmed = true))
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `removing a code sends the set without it`() = runTest {
        slots.add(confirmed = true)
        slots.add(confirmed = true)
        transport.sent.clear()

        slots.remove("code-0")

        assertEquals(listOf(FamilySlots.hashHex("code-1")), transport.sent.single().second)
        assertEquals(listOf("code-1"), store.codes)
    }

    @Test
    fun `without a family purchase nothing is sent`() = runTest {
        play.held = listOf(held("nyx"))

        assertEquals(SlotsResult.NoFamilyPurchase, slots.add(confirmed = true))
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `a rejected set keeps the rows`() = runTest {
        slots.add(confirmed = true)
        transport.reply = SlotsReply.REJECTED

        assertEquals(SlotsResult.Rejected, slots.add(confirmed = true))
        assertEquals(SlotsResult.Rejected, slots.remove("code-0"))
        assertEquals(listOf("code-0"), store.codes)
    }

    @Test
    fun `reset sends the empty set and then drops the rows`() = runTest {
        slots.add(confirmed = true)
        slots.add(confirmed = true)
        transport.sent.clear()

        assertEquals(SlotsResult.Done(emptyList()), slots.reset())

        assertEquals(emptyList<String>(), transport.sent.single().second)
        assertEquals(emptyList<String>(), store.codes)
    }

    @Test
    fun `a cancelled caller still ends with the rows in step with the issuer`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gated = SlotsTransport { _, _ ->
            gate.await()
            SlotsReply.OK
        }
        val job = launch { FamilySlots(store, gated, play) { "code-x" }.add(confirmed = true) }
        runCurrent()

        job.cancel()
        gate.complete(Unit)
        job.join()

        assertEquals(listOf("code-x"), store.codes)
    }

    @Test
    fun `a failed reset keeps the rows`() = runTest {
        slots.add(confirmed = true)
        transport.reply = SlotsReply.UNREACHABLE

        assertEquals(SlotsResult.Failed, slots.reset())
        assertEquals(listOf("code-0"), store.codes)
    }
}
