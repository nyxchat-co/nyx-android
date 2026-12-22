package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PayKeysTest {
    private val nowMs = MID_DECEMBER
    private val nowSeconds = MID_DECEMBER / 1000

    private fun keys(source: PayKeysSource, state: MemoryState = MemoryState(), crypto: PayCrypto = ContractCrypto()) = PayKeys(crypto, AnyDirectoryKey, source, state) { nowMs }

    @Test
    fun `a document is fetched, accepted and its version kept as the floor`() = runTest {
        val state = MemoryState()
        val source = SequenceKeysSource(keysDocument(3, nowSeconds + 1000, "2026-12"))

        assertNotNull(keys(source, state).blind("2026-12"))

        assertEquals(3, state.highestVersion)
    }

    @Test
    fun `a document older than the highest one seen is refused as a rollback and not kept`() = runTest {
        val state = MemoryState().apply { highestVersion = 5 }
        val source = SequenceKeysSource(keysDocument(4, nowSeconds + 1000, "2026-12"))

        assertNull(keys(source, state).blind("2026-12"))

        assertEquals(5, state.highestVersion)
        assertNull(state.document)
    }

    @Test
    fun `a document past its expiry is refused`() = runTest {
        val state = MemoryState()
        val source = SequenceKeysSource(keysDocument(1, nowSeconds - 1, "2026-12"))

        assertNull(keys(source, state).blind("2026-12"))

        assertNull(state.document)
    }

    @Test
    fun `the held document is checked on every use and stops working at its expiry`() = runTest {
        var clock = nowMs
        val state = MemoryState()
        val crypto = ContractCrypto()
        val source = SequenceKeysSource(keysDocument(1, nowSeconds + 100, "2026-12"), keysDocument(2, nowSeconds + 100_000, "2026-12"))
        val keys = PayKeys(crypto, AnyDirectoryKey, source, state) { clock }

        assertNotNull(keys.blind("2026-12"))
        assertEquals(1, source.fetches)
        clock += 50_000
        assertNotNull(keys.blind("2026-12"))
        assertEquals(1, source.fetches)
        clock += 100_000
        assertNotNull(keys.blind("2026-12"))

        assertEquals(2, source.fetches)
        assertEquals(2, state.highestVersion)
    }

    @Test
    fun `every check carries the highest version accepted so far`() = runTest {
        val state = MemoryState()
        val crypto = ContractCrypto()
        val source = SequenceKeysSource(keysDocument(2, nowSeconds + 1000, "2026-12"), keysDocument(3, nowSeconds + 1000, "2026-12", "2027-01"))
        val keys = keys(source, state, crypto)

        keys.blind("2026-12")
        keys.blind("2027-01")

        assertEquals(0L, crypto.minVersionsSeen.first())
        assertEquals(listOf(0L, 2L, 2L, 2L, 2L, 3L, 3L), crypto.minVersionsSeen)
        assertEquals(3, state.highestVersion)
    }

    @Test
    fun `a fetched document without the epoch asked for gives no tokens`() = runTest {
        val source = SequenceKeysSource(keysDocument(1, nowSeconds + 1000, "2026-12"))

        assertNull(keys(source).blind("2027-02"))
    }

    @Test
    fun `no route to a document gives no tokens`() = runTest {
        assertNull(keys(SequenceKeysSource()).blind("2026-12"))
    }
}
