package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PayEngineCredentialsTest {
    private val signed = IssueReply.Signed(ByteArray(8))
    private val unacknowledgedPlay = EntitlementSource { listOf(Credential("play", "play-token", unacknowledged = true)) }
    private val acknowledgedPlay = EntitlementSource { listOf(Credential("play", "play-token")) }

    @Test
    fun `an unacknowledged purchase is shown to the issuer even when a code covers the month`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val issuer = ScriptedIssuer(signed)
        val state = MemoryState()

        engineOf(wallet = wallet, issuer = issuer, state = state, entitlements = setOf(StaticEntitlement("code"), unacknowledgedPlay)).ensureIssued()

        assertEquals(listOf("play"), issuer.credentials)
        assertFalse(state.lapsed)
    }

    @Test
    fun `an acknowledged purchase is not shown while the wallet holds the month`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val issuer = ScriptedIssuer(signed)

        engineOf(wallet = wallet, issuer = issuer, entitlements = setOf(StaticEntitlement("code"), acknowledgedPlay)).ensureIssued()

        assertTrue(issuer.requests.isEmpty())
    }

    @Test
    fun `an unacknowledged purchase is shown once a process, and without the renewal wait`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 2) }
        val issuer = ScriptedIssuer(signed)
        val pauses = Pauses()
        val engine = engineOf(wallet = wallet, issuer = issuer, pauses = pauses, entitlements = setOf(unacknowledgedPlay), now = LATE_DECEMBER)

        engine.ensureIssued()
        engine.ensureIssued()

        assertEquals(1, issuer.requests.size)
        assertTrue(pauses.taken.isEmpty())
        assertEquals(4, wallet.freshCount("2027-01"))
    }

    @Test
    fun `a purchase the issuer does not know does not lapse a person another credential covers`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))

        engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(unacknowledgedPlay)).ensureIssued()

        assertFalse(state.lapsed)
    }

    @Test
    fun `already_issued for one credential goes on to the next`() = runTest {
        val wallet = MemoryWallet()
        val issuer = ScriptedIssuer(IssueReply.Refused("already_issued"), signed)

        engineOf(wallet = wallet, issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code"))).ensureIssued()

        assertEquals(listOf("play", "code"), issuer.credentials)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a typed code the issuer refuses is reported refused although the month is covered`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val state = MemoryState()
        val engine = engineOf(wallet = wallet, state = state, issuer = ScriptedIssuer(IssueReply.Refused("not_entitled")))

        assertEquals(IssueResult.REFUSED, engine.issueWith(Credential("code", "wrong")))
        assertFalse(state.lapsed)
    }

    @Test
    fun `a typed code the issuer signs is reported issued`() = runTest {
        val wallet = MemoryWallet().apply { give("2026-12", 3) }
        val engine = engineOf(wallet = wallet, issuer = ScriptedIssuer(signed))

        assertEquals(IssueResult.ISSUED, engine.issueWith(Credential("code", "right")))
        assertEquals(7, wallet.freshCount("2026-12"))
    }

    @Test
    fun `a typed code that cannot be asked about is neither accepted nor refused`() = runTest {
        val engine = engineOf(issuer = ScriptedIssuer(IssueReply.Unreachable))

        assertEquals(IssueResult.UNKNOWN, engine.issueWith(Credential("code", "later")))
    }

    @Test
    fun `a code typed after a lapse is tried again when its answer was lost, and a refused one leaves the lapse`() = runTest {
        val state = MemoryState(lapsed = true)
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)
        val engine = engineOf(state = state, issuer = issuer, entitlements = setOf(StaticEntitlement("code")))

        assertEquals(IssueResult.UNKNOWN, engine.issueWith(Credential("code", "paid")))
        engine.ensureIssued()
        assertTrue(issuer.requests.size > 1)

        val stillLapsed = MemoryState(lapsed = true)
        engineOf(state = stillLapsed, issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))).issueWith(Credential("code", "wrong"))
        assertTrue(stillLapsed.lapsed)
    }

    @Test
    fun `a store purchase is asked before a code`() = runTest {
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"))

        engineOf(issuer = issuer, entitlements = setOf(StaticEntitlement("code"), StaticEntitlement("play"))).ensureIssued()

        assertEquals(listOf("play", "code"), issuer.credentials)
    }

    @Test
    fun `no bytes are posted under two credentials`() = runTest {
        val issuer = ScriptedIssuer(IssueReply.Refused("not_entitled"), signed)

        engineOf(issuer = issuer, entitlements = setOf(StaticEntitlement("play", "code"))).ensureIssued()

        assertEquals(listOf("play", "code"), issuer.credentials)
        assertFalse(issuer.requests[0].contentEquals(issuer.requests[1]))
    }

    @Test
    fun `a typed code does not reuse another credential's request, and the owner is written before the send`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)
        val engine = engineOf(wallet = wallet, state = state, issuer = issuer)

        assertEquals(IssueResult.UNKNOWN, engine.issueWith(Credential("play", "purchase")))
        val playOwner = state.owners.getValue("2026-12")
        assertEquals(64, playOwner.length)
        assertEquals(IssueResult.ISSUED, engine.issueWith(Credential("code", "typed")))

        assertFalse(issuer.requests[0].contentEquals(issuer.requests[1]))
    }

    @Test
    fun `the same credential is posted the same bytes again`() = runTest {
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)
        val engine = engineOf(issuer = issuer)

        engine.issueWith(Credential("code", "typed"))
        engine.issueWith(Credential("code", "typed"))

        assertTrue(issuer.requests[0].contentEquals(issuer.requests[1]))
    }

    @Test
    fun `a pending request with no owner counts as foreign`() = runTest {
        val wallet = MemoryWallet().apply { savePending("2026-12", PendingBatch("old".toByteArray(), "old-request".toByteArray()), ByteArray(0)) }
        val issuer = ScriptedIssuer(signed)

        engineOf(wallet = wallet, issuer = issuer).ensureIssued()

        assertFalse(String(issuer.requests.single()) == "old-request")
    }

    @Test
    fun `an unacknowledged purchase gets its own request while a code's is pending`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Unreachable, signed)
        val crypto = ContractCrypto()
        engineOf(wallet = wallet, state = state, crypto = crypto, issuer = issuer).issueWith(Credential("code", "value-code"))

        engineOf(wallet = wallet, state = state, crypto = crypto, issuer = issuer, entitlements = setOf(StaticEntitlement("code"), unacknowledgedPlay)).ensureIssued()

        assertEquals(listOf("code", "play"), issuer.credentials)
        assertFalse(issuer.requests[0].contentEquals(issuer.requests[1]))
    }

    @Test
    fun `too_early for a typed code clears a lapse and is reported as not yet`() = runTest {
        val state = MemoryState(lapsed = true)
        val engine = engineOf(state = state, issuer = ScriptedIssuer(IssueReply.Refused("too_early")))

        assertEquals(IssueResult.NOT_YET, engine.issueWith(Credential("code", "typed")))
        assertFalse(state.lapsed)
    }

    @Test
    fun `already_issued for a typed code is reported as such`() = runTest {
        val engine = engineOf(issuer = ScriptedIssuer(IssueReply.Refused("already_issued")))

        assertEquals(IssueResult.ALREADY_ISSUED, engine.issueWith(Credential("code", "typed")))
    }

    @Test
    fun `a typed code forgets the used up month only when the issuer answers it, and one the month is used up for keeps the lapse off`() = runTest {
        data class Case(val name: String, val reply: IssueReply, val before: Boolean, val remembered: Boolean, val lapsed: Boolean, val keys: Boolean = true)
        listOf(
            Case("signed", IssueReply.Signed(ByteArray(8)), before = true, remembered = false, lapsed = false),
            Case("an answer that is lost", IssueReply.Unreachable, before = true, remembered = true, lapsed = false),
            Case("an issuer that is down", IssueReply.Refused("unavailable"), before = true, remembered = true, lapsed = false),
            Case("no keys to blind with", IssueReply.Unreachable, before = true, remembered = true, lapsed = false, keys = false),
            Case("refused", IssueReply.Refused("not_entitled"), before = true, remembered = true, lapsed = true),
            Case("used up itself", IssueReply.Refused("already_issued"), before = false, remembered = true, lapsed = false),
        ).forEach { case ->
            val state = MemoryState(lapsed = true).apply { if (case.before) usedUps += "2026-12" }

            val documents = if (case.keys) arrayOf(keysDocument(1, Long.MAX_VALUE / 2000, "2026-12", "2027-01")) else emptyArray()

            engineOf(state = state, source = SequenceKeysSource(*documents), issuer = ScriptedIssuer(case.reply)).issueWith(Credential("code", "typed"))

            assertEquals(case.name, case.remembered, "2026-12" in state.usedUps)
            assertEquals(case.name, case.lapsed, state.lapsed)
        }
    }

    @Test
    fun `a typed code the month is used up for holds off no other credential`() = runTest {
        val wallet = MemoryWallet()
        val issuer = ScriptedIssuer(IssueReply.Refused("already_issued"), IssueReply.Signed(ByteArray(8)))
        val engine = engineOf(wallet = wallet, issuer = issuer, entitlements = setOf(StaticEntitlement("play")))

        engine.issueWith(Credential("code", "typed"))
        engine.ensureIssued()

        assertEquals(listOf("code", "play"), issuer.credentials)
        assertEquals(4, wallet.freshCount("2026-12"))
    }

    @Test
    fun `too_early from one credential does not hide an activation code the issuer signs`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val issuer = ScriptedIssuer(IssueReply.Refused("too_early"), signed)
        val codes = EntitlementSource { listOf(Credential("code", "family"), Credential("code", "activation")) }

        engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(codes)).ensureIssued()

        assertEquals(2, issuer.requests.size)
        assertEquals(4, wallet.freshCount("2026-12"))
        assertEquals(null, state.notBefore("wait-2026-12"))
    }

    @Test
    fun `too_early from every credential holds the epoch`() = runTest {
        val state = MemoryState()
        val engine = engineOf(state = state, issuer = ScriptedIssuer(IssueReply.Refused("too_early")), pauses = Pauses(cutBy = kotlinx.coroutines.CancellationException("cut")))

        try {
            engine.ensureIssued()
        } catch (_: kotlinx.coroutines.CancellationException) {
        }

        assertTrue(state.notBefore("wait-2026-12")!! > MID_DECEMBER)
    }

    @Test
    fun `a tag left by another request never lets a pending be reused`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        wallet.savePending("2026-12", PendingBatch("old-state".toByteArray(), "old-request".toByteArray()), ByteArray(32))
        state.setPendingOwner("2026-12", tagOf("other-request".toByteArray(), Credential("code", "value-code")))
        val issuer = ScriptedIssuer(signed)

        engineOf(wallet = wallet, state = state, issuer = issuer).ensureIssued()

        assertFalse(String(issuer.requests.single()) == "old-request")
        assertEquals(null, state.pendingOwner("2026-12"))
    }

    @Test
    fun `the credential whose request is held is asked before an expired code`() = runTest {
        val wallet = MemoryWallet()
        val state = MemoryState()
        val activation = Credential("code", "activation")
        wallet.savePending("2026-12", PendingBatch("state".toByteArray(), "held-request".toByteArray()), ByteArray(32))
        state.setPendingOwner("2026-12", tagOf("held-request".toByteArray(), activation))
        val issuer = ScriptedIssuer(signed)
        val codes = EntitlementSource { listOf(Credential("code", "expired-family"), activation) }

        engineOf(wallet = wallet, state = state, issuer = issuer, entitlements = setOf(codes)).ensureIssued()

        assertEquals("held-request", String(issuer.requests.first()))
        assertEquals(1, issuer.requests.size)
    }

    private fun tagOf(request: ByteArray, credential: Credential): String = java.security.MessageDigest.getInstance("SHA-256").digest(request + credential.kind.toByteArray() + 0 + credential.value.toByteArray()).joinToString("") { "%02x".format(it) }
}
