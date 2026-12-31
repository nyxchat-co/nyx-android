package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PayEngineIssueTest {
    private val signed = IssueReply.Signed(ByteArray(8))

    @Test
    fun `a first activation issues this month's batch with no wait`() = runTest {
        val wallet = MemoryWallet()
        val pauses = Pauses()

        engineOf(wallet = wallet, pauses = pauses).ensureIssued()

        assertEquals(4, wallet.freshCount("2026-12"))
        assertTrue(pauses.taken.isEmpty())
    }

    @Test
    fun `the early batch of the next month waits a random time of up to six hours first`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val pauses = Pauses()

        engineOf(wallet = wallet, pauses = pauses, now = LATE_DECEMBER).ensureIssued()

        assertEquals(1, pauses.taken.size)
        assertTrue(pauses.taken.single() in 0 until PayEngine.RENEWAL_SPREAD_MS)
        assertEquals(4, wallet.freshCount("2027-01"))
    }

    @Test
    fun `a month that has started is asked for at once though older tokens are held`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-11", 2) }
        val pauses = Pauses()

        engineOf(wallet = wallet, pauses = pauses).ensureIssued()

        assertTrue(pauses.taken.isEmpty())
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a signed reply keeps the day it says by the rules of its kind`() = runTest {
        data class Case(val name: String, val kind: String, val held: LocalDate?, val told: LocalDate?, val kept: LocalDate?)
        listOf(
            Case("a code's first date", "code", null, LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 10)),
            Case("a code takes a later date", "code", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 2, 10), LocalDate.of(2027, 2, 10)),
            Case("a code keeps the later date", "code", LocalDate.of(2027, 2, 10), LocalDate.of(2027, 1, 10), LocalDate.of(2027, 2, 10)),
            Case("a store purchase keeps the latest date", "play", LocalDate.of(2027, 2, 10), LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 10)),
            Case("a store date whose last day is today is a grace period and is ignored", "play", LocalDate.of(2027, 1, 10), LocalDate.of(2026, 12, 11), LocalDate.of(2027, 1, 10)),
            Case("a reply with no date leaves the one kept", "play", LocalDate.of(2027, 1, 10), null, LocalDate.of(2027, 1, 10)),
        ).forEach { case ->
            val state = MemoryState().apply { case.held?.let { paidThroughs[case.kind] = it } }
            val issuer = ScriptedIssuer(IssueReply.Signed(ByteArray(8), case.told))

            engineOf(state = state, issuer = issuer, entitlements = setOf(StaticEntitlement(case.kind))).ensureIssued()

            assertEquals(case.name, case.kept, state.paidThroughs[case.kind])
        }
    }

    private fun tagOf(value: String) = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `a signed 9999 reply for a code sets the lifetime owner and leaves the code date alone`() = runTest {
        val state = MemoryState().apply { paidThroughs["code"] = LocalDate.of(2027, 1, 10) }
        val issuer = ScriptedIssuer(IssueReply.Signed(ByteArray(8), LIFETIME_DAY))

        engineOf(state = state, issuer = issuer).issueWith(Credential("code", "forever"))

        assertEquals(tagOf("forever"), state.lifetimeOwner)
        assertEquals(LocalDate.of(2027, 1, 10), state.paidThroughs["code"])
    }

    @Test
    fun `a 9999 reply for a store purchase is no lifetime`() = runTest {
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Signed(ByteArray(8), LIFETIME_DAY))

        engineOf(state = state, issuer = issuer).issueWith(Credential("play", "purchase"))

        assertNull(state.lifetimeOwner)
    }

    @Test
    fun `not_entitled clears the lifetime owner only for the code that set it`() = runTest {
        val state = MemoryState().apply { lifetimeOwner = tagOf("forever") }
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))
        val engine = engineOf(state = state, issuer = issuer)

        engine.issueWith(Credential("code", "another"))
        assertEquals(tagOf("forever"), state.lifetimeOwner)

        engine.issueWith(Credential("code", "forever"))
        assertNull(state.lifetimeOwner)
    }

    @Test
    fun `not_entitled met while issuing clears the lifetime owner of that code`() = runTest {
        val state = MemoryState().apply { lifetimeOwner = tagOf("value-code") }

        engineOf(state = state, issuer = ScriptedIssuer(IssueReply.Refused("not_entitled")), entitlements = setOf(StaticEntitlement("code"))).ensureIssued()

        assertNull(state.lifetimeOwner)
    }

    @Test
    fun `the status is read again once a batch is settled`() = runTest {
        var refreshed = 0

        engineOf(tokensChanged = { refreshed++ }).ensureIssued()

        assertEquals(1, refreshed)
    }

    @Test
    fun `the epochs a wallet wants follow the month and the week before the next`() {
        listOf(
            MID_DECEMBER to listOf("2026-12"),
            LATE_DECEMBER to listOf("2026-12", "2027-01"),
        ).forEach { (now, expected) -> assertEquals(expected, PayEpoch.wanted(now)) }
    }

    @Test
    fun `in the last week both this and next month are issued`() = runTest {
        val wallet = MemoryWallet()

        engineOf(wallet = wallet, now = LATE_DECEMBER).ensureIssued()

        assertEquals(4, wallet.freshCount("2026-12"))
        assertEquals(4, wallet.freshCount("2027-01"))
    }

    @Test
    fun `a wallet that holds the batch asks nobody`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val issuer = ScriptedIssuer(signed)

        engineOf(wallet = wallet, issuer = issuer).ensureIssued()

        assertTrue(issuer.requests.isEmpty())
    }

    @Test
    fun `without a credential nothing is asked and nothing lapses`() = runTest {
        val issuer = ScriptedIssuer(signed)
        val state = MemoryState()

        engineOf(issuer = issuer, state = state, entitlements = emptySet()).ensureIssued()

        assertTrue(issuer.requests.isEmpty())
        assertFalse(state.lapsed)
    }

    @Test
    fun `a request that got no answer is posted again with the same bytes and blinded once`() = runTest {
        val wallet = MemoryWallet()
        val crypto = ContractCrypto()
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)
        val engine = engineOf(wallet = wallet, crypto = crypto, issuer = issuer)

        engine.ensureIssued()
        assertEquals(setOf("2026-12"), wallet.pendingEpochs())
        assertEquals(0, wallet.freshCount("2026-12"))
        engine.ensureIssued()

        assertEquals(2, issuer.requests.size)
        assertArrayEquals(issuer.requests[0], issuer.requests[1])
        assertEquals(1, crypto.blinds)
        assertEquals(4, wallet.freshCount("2026-12"))
        assertTrue(wallet.pendingEpochs().isEmpty())
    }

    @Test
    fun `a batch survives the engine that blinded it`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val crypto = ContractCrypto()
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)

        engineOf(wallet = wallet, state = state, crypto = crypto, issuer = issuer).ensureIssued()
        engineOf(wallet = wallet, state = state, crypto = crypto, issuer = issuer).ensureIssued()

        assertArrayEquals(issuer.requests[0], issuer.requests[1])
        assertEquals(1, crypto.blinds)
    }

    private val usedUp = IssueReply.Refused("already_issued")
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `already_issued remembers the month, drops the batch and asks again a day later`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(usedUp, usedUp, signed)
        var told = 0
        var now = MID_DECEMBER
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer, clock = { now }, tokensChanged = { told++ })

        engine.ensureIssued()
        now += day - 1
        engine.ensureIssued()

        assertEquals(1, issuer.requests.size)
        assertEquals(setOf("2026-12"), state.usedUps)
        assertTrue(told > 0)
        assertTrue(wallet.pendingEpochs().isEmpty())

        now += 1
        engine.ensureIssued()
        assertEquals(2, issuer.requests.size)
        now += day
        engine.ensureIssued()

        assertTrue(state.usedUps.isEmpty())
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a month used up does not delay the batch of the next one`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(usedUp, signed)

        engineOf(wallet = wallet, state = state, issuer = issuer, now = LATE_DECEMBER).ensureIssued(immediate = true)

        assertEquals(4, wallet.freshCount("2027-01"))
        assertEquals(setOf("2026-12"), state.usedUps)
    }

    @Test
    fun `a new purchase forgets the used up month and its hold`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(usedUp, IssueReply.Unreachable)
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer)
        engine.ensureIssued()

        engine.resume()

        assertEquals(2, issuer.requests.size)
        assertTrue(state.usedUps.isEmpty())
    }

    @Test
    fun `already_issued is no lapse for a code and lifts one, and of a Play purchase it proves no payment`() = runTest {
        data class Case(val name: String, val kinds: List<String>, val replies: List<IssueReply>, val lapsedBefore: Boolean, val lapsed: Boolean, val remembered: Boolean)
        val refused = IssueReply.Refused("not_entitled")
        listOf(
            Case("a code over a refused purchase", listOf("play", "code"), listOf(refused, usedUp), false, lapsed = false, remembered = true),
            Case("a code over a refused one", listOf("code", "code"), listOf(usedUp, refused), false, lapsed = false, remembered = true),
            Case("a code lifts a lapse", listOf("code"), listOf(usedUp), true, lapsed = false, remembered = true),
            Case("a Play purchase alone", listOf("play"), listOf(usedUp), false, lapsed = false, remembered = true),
            Case("a Play purchase beside a code that ended is not lapsed", listOf("play", "code"), listOf(usedUp, refused), false, lapsed = false, remembered = true),
            Case("a Play purchase beside a refused code lifts no lapse", listOf("play", "code"), listOf(usedUp, refused), true, lapsed = true, remembered = true),
            Case("a Play purchase lifts no lapse", listOf("play"), listOf(usedUp), true, lapsed = true, remembered = true),
        ).forEach { case ->
            val state = MemoryState(lapsed = case.lapsedBefore)
            val issuer = ScriptedIssuer(*case.replies.toTypedArray())

            engineOf(state = state, issuer = issuer, entitlements = setOf(StaticEntitlement(*case.kinds.toTypedArray()))).ensureIssued()

            assertEquals(case.name, case.lapsed, state.lapsed)
            assertEquals(case.name, case.remembered, "2026-12" in state.usedUps)
        }
    }

    @Test
    fun `rate_limited waits a minute and asks again with the same bytes`() = runTest {
        val wallet = MemoryWallet()
        val pauses = Pauses()
        val issuer = ScriptedIssuer(IssueReply.Refused("rate_limited"), signed)

        engineOf(wallet = wallet, issuer = issuer, pauses = pauses).ensureIssued()

        assertEquals(listOf(PayEngine.RATE_LIMIT_WAIT_MS), pauses.taken)
        assertArrayEquals(issuer.requests[0], issuer.requests[1])
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a refusal other than not_entitled stops this pass and keeps the batch for the next`() = runTest {
        listOf("unavailable", "bad_request").forEach { code ->
            val wallet = MemoryWallet()
            val state = MemoryState()

            engineOf(wallet = wallet, state = state, issuer = ScriptedIssuer(IssueReply.Refused(code))).ensureIssued()

            assertEquals(code, setOf("2026-12"), wallet.pendingEpochs())
            assertFalse(code, state.lapsed)
        }
    }

    @Test
    fun `not_entitled for the month under way from every credential lapses and stops issuing`() = runTest {
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))
        val engine = engineOf(state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code")))

        engine.ensureIssued()
        assertTrue(state.lapsed)
        assertEquals(listOf("play", "code"), issuer.credentials)
        engine.ensureIssued()

        assertEquals(2, issuer.requests.size)
    }

    @Test
    fun `not_entitled for next month asked early is the end of what was paid, not a lapse, and keeps the month's tokens`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code")), now = LATE_DECEMBER)

        engine.ensureIssued()
        assertFalse(state.lapsed)
        engine.ensureIssued()

        assertEquals("next month is not asked again before it starts", 2, issuer.requests.size)
        assertEquals(2, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a month refused early is asked again once it starts, and a refusal then lapses`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))
        var now = LATE_DECEMBER
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("code")), clock = { now })

        engine.ensureIssued()
        assertFalse(state.lapsed)
        now = PayEpoch.startMillis("2027-01") + 60_000
        engine.ensureIssued()

        assertEquals(2, issuer.requests.size)
        assertTrue(state.lapsed)
    }

    @Test
    fun `a later credential that is entitled issues the batch and no lapse is set`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"), signed)

        engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code"))).ensureIssued()

        assertFalse(state.lapsed)
        assertEquals(listOf("play", "code"), issuer.credentials)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `the renewal's not-before time is drawn once and survives a reconnect`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val state = MemoryState()
        val cut = Pauses(cutBy = CancellationException("the socket went"))
        runCatching { engineOf(wallet = wallet, state = state, pauses = cut, now = LATE_DECEMBER).ensureIssued() }

        val resumed = Pauses()
        engineOf(wallet = wallet, state = state, pauses = resumed, now = LATE_DECEMBER).ensureIssued()

        assertEquals(1, cut.taken.size)
        assertEquals(cut.taken, resumed.taken)
        assertEquals(1, state.notBefores.keys.count { it.endsWith("2027-01") })
        assertEquals(4, wallet.freshCount("2027-01"))
    }

    @Test
    fun `a renewal asleep does not hold the lock, so resume issues at once`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val gate = CompletableDeferred<Unit>()
        val engine = engineOf(wallet = wallet, pauses = Pauses(gate = gate), now = LATE_DECEMBER)
        val renewal = launch { engine.ensureIssued() }
        runCurrent()

        engine.resume()

        assertEquals(4, wallet.freshCount("2027-01"))
        gate.complete(Unit)
        renewal.join()
        assertEquals(4, wallet.freshCount("2027-01"))
    }

    @Test
    fun `resume lifts the lapse and issues`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState(lapsed = true)

        engineOf(wallet = wallet, state = state).resume()

        assertFalse(state.lapsed)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `too_early for a code sets no lapse and posts the same bytes after the hold`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState(lapsed = false)
        var time = MID_DECEMBER
        val pauses = Pauses(onPause = { time += it })
        val issuer = ScriptedIssuer(IssueReply.Refused("too_early"), signed)

        engineOf(wallet = wallet, state = state, issuer = issuer, pauses = pauses, clock = { time }).ensureIssued()

        assertFalse(state.lapsed)
        val held = pauses.taken.single()
        assertTrue(held in PayEngine.RENEWAL_SPREAD_MS until 2 * PayEngine.RENEWAL_SPREAD_MS)
        assertEquals(2, issuer.requests.size)
        assertArrayEquals(issuer.requests[0], issuer.requests[1])
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a held epoch is not asked early, and resume asks at once`() = runTest {
        val wallet = MemoryWallet()
        val issuer = ScriptedIssuer(IssueReply.Refused("too_early"), signed)
        val engine = engineOf(wallet = wallet, issuer = issuer, pauses = Pauses(cutBy = CancellationException("cut")))

        engine.ensureIssued(immediate = true)
        assertEquals(1, issuer.requests.size)

        try {
            engine.ensureIssued()
        } catch (_: CancellationException) {
        }
        assertEquals(1, issuer.requests.size)

        engine.resume()
        assertEquals(2, issuer.requests.size)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `run funds and gives to devices before it sleeps through a too_early hold`() = runTest {
        var linkedAsked = 0
        val devices = object : PayDevices {
            override suspend fun isMain() = true
            override suspend fun linked(): List<String> = emptyList<String>().also { linkedAsked++ }
            override suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>) = Unit
        }
        var askedAtFirstPause = -1
        val pauses = Pauses(cutBy = CancellationException("cut"), onPause = { if (askedAtFirstPause < 0) askedAtFirstPause = linkedAsked })
        val engine = engineOf(issuer = ScriptedIssuer(IssueReply.Refused("too_early")), pauses = pauses, devices = devices)

        try {
            engine.run()
        } catch (_: CancellationException) {
        }

        assertEquals(1, askedAtFirstPause)
    }

    @Test
    fun `a lapse ends when a purchase or a code kept here is paid again, asked for once a day`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState(lapsed = true)
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"), IssueReply.Refused("not_entitled"), signed)
        var now = MID_DECEMBER
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code")), clock = { now })

        engine.ensureIssued()
        now += 60 * 60 * 1000
        engine.ensureIssued()
        assertTrue(state.lapsed)
        assertEquals(listOf("play", "code"), issuer.credentials)

        now += 24 * 60 * 60 * 1000
        engine.ensureIssued()
        assertFalse(state.lapsed)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a lapse kept by 1_0_0 while the month was paid is lifted at the next session, with nothing asked`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val state = MemoryState(lapsed = true)
        val issuer = ScriptedIssuer(signed)
        var told = 0

        engineOf(wallet = wallet, state = state, issuer = issuer, tokensChanged = { told++ }).ensureIssued()

        assertFalse(state.lapsed)
        assertEquals(1, told)
        assertTrue(issuer.requests.isEmpty())
    }
}
