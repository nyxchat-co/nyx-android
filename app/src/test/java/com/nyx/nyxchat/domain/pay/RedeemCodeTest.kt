package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class RedeemCodeTest {
    private class Codes : CodeStore {
        val kept = mutableListOf<Pair<String, String>>()
        var locked: Throwable? = null
        override suspend fun put(kind: String, code: String) {
            locked?.let { throw it }
            kept += kind to code
        }
        override suspend fun drop(kind: String, code: String) {
            kept -= kind to code
        }
        override suspend fun has(kind: String) = kept.any { it.first == kind }
    }

    private val refused = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
    private val codes = Codes()
    private var issued = 0
    private var answers = ArrayDeque(listOf(IssueResult.ISSUED))
    private var main = true
    private val devices = object : PayDevices {
        override suspend fun isMain() = main
        override suspend fun linked(): List<String> = emptyList()
        override suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>) = Unit
    }
    private val useCase = RedeemCodeUseCase(codes, IssueCode { _, _ -> issued++.let { answers.removeFirstOrNull() ?: IssueResult.UNKNOWN } }, subscriptionUseCase(FakeUiState(), FakeFacts(), FakePlayStore()), devices)

    @Test
    fun `a code is trimmed, stored and the engine issues at once`() = runTest {
        val result = useCase.invoke("  Ab-Cd_9  ")

        assertEquals(RedeemResult.ACCEPTED, result)
        assertEquals(listOf("code" to "Ab-Cd_9"), codes.kept)
        assertEquals(1, issued)
    }

    @Test
    fun `a blank entry stores nothing`() = runTest {
        assertEquals(RedeemResult.EMPTY, useCase.invoke("   "))
        assertEquals(emptyList<Pair<String, String>>(), codes.kept)
        assertEquals(0, issued)
    }

    @Test
    fun `a code the issuer refuses is dropped again`() = runTest {
        answers = ArrayDeque(listOf(IssueResult.REFUSED))

        val result = useCase.invoke("wrong")

        assertEquals(RedeemResult.REFUSED, result)
        assertEquals(emptyList<Pair<String, String>>(), codes.kept)
        assertEquals(1, issued)
    }

    @Test
    fun `a code kept while the issuer cannot be reached stays for the next try`() = runTest {
        answers = ArrayDeque(listOf(IssueResult.UNKNOWN))

        assertEquals(RedeemResult.UNKNOWN, useCase.invoke("later"))
        assertEquals(listOf("code" to "later"), codes.kept)
    }

    @Test
    fun `a code used for this month is kept and told so`() = runTest {
        answers = ArrayDeque(listOf(IssueResult.ALREADY_ISSUED))

        assertEquals(RedeemResult.ALREADY_ISSUED, useCase.invoke("again"))
        assertEquals(listOf("code" to "again"), codes.kept)
    }

    @Test
    fun `a code the issuer finds too early is kept and told so`() = runTest {
        answers = ArrayDeque(listOf(IssueResult.NOT_YET))

        assertEquals(RedeemResult.NOT_YET, useCase.invoke("soon"))
        assertEquals(listOf("code" to "soon"), codes.kept)
    }

    @Test
    fun `a code the lock found waiting for its answer is kept, and one it kept from the store is not told so`() = runTest {
        val locking = RedeemCodeUseCase(codes, IssueCode { _, _ -> throw refused }, subscriptionUseCase(FakeUiState(), FakeFacts(), FakePlayStore()), devices)

        assertEquals(RedeemResult.UNKNOWN, locking.invoke("paid"))
        assertEquals(listOf("code" to "paid"), codes.kept)

        codes.locked = refused
        assertEquals(RedeemResult.EMPTY, locking.invoke("late"))
        assertEquals(listOf("code" to "paid"), codes.kept)
    }

    @Test
    fun `a linked device stores and asks nothing`() = runTest {
        main = false

        assertEquals(RedeemResult.REFUSED, useCase.invoke("typed"))
        assertEquals(emptyList<Pair<String, String>>(), codes.kept)
        assertEquals(0, issued)
    }
}
