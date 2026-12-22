package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.domain.pay.FamilySlots
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vector of the issuer's contract (nyx-pay `POST /v1/trial`). */
class TrialWorkTest {
    private val code = "AAECAwQFBgcICQoLDA0ODw"
    private val h = "5d2611d5a4dd2b40b277dfdb5ecf5b49819150d7d5c62f4eef960cb0c24db20c"
    private val firstNonce = 134013L
    private val digest = "0000b014106d89bd4dc787aa85b6be8037c6e2f8686ec8f4ec9f0a09011dfc3d"

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `the hash of the code and the first nonce for sixteen bits are the issuer's vector`() = runTest {
        assertEquals(h, FamilySlots.hashHex(code))
        assertEquals(firstNonce, TrialWork.solve(h, 16))
        assertEquals(digest, hex(TrialSearch(h).digest(firstNonce)))
    }

    @Test
    fun `the work holds with as many leading zero bits as asked and not with more`() {
        val bytes = TrialSearch(h).digest(firstNonce)

        listOf(0 to true, 8 to true, 16 to true, 17 to false, 22 to false).forEach { (bits, holds) ->
            assertEquals("$bits bits", holds, TrialWork.holds(bytes, bits))
        }
    }

    @Test
    fun `a search that is cancelled stops`() = runTest {
        val running = CompletableDeferred<Unit>()
        val search = launch(Dispatchers.Default) {
            running.complete(Unit)
            TrialWork.solve(h, 60)
        }
        running.await()

        search.cancelAndJoin()

        assertTrue(search.isCancelled)
    }
}
