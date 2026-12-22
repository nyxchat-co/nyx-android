package com.nyx.nyxchat.data.pay

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PayHttpTest {
    private val request = PayRequest(listOf("issuer.onion"), "/v1/issue", "https://mediator/v1/issue", "{}")

    private class Route(val name: String, val log: MutableList<String>, val answer: PayResponse?) : PayRoute {
        override suspend fun send(request: PayRequest): PayResponse? {
            log += name
            return answer
        }
    }

    private fun chain(log: MutableList<String>, vararg answers: PayResponse?) = PayHttp { answers.mapIndexed { i, answer -> Route("route$i", log, answer) } }

    @Test
    fun `routes are tried in order until one reaches the other end`() = runTest {
        val log = mutableListOf<String>()
        val answer = PayResponse(200, "ok")

        val got = chain(log, null, null, answer, PayResponse(200, "never")).send(request)

        assertSame(answer, got)
        assertEquals(listOf("route0", "route1", "route2"), log)
    }

    @Test
    fun `a refusal of the service is an answer and no other route is tried`() = runTest {
        val log = mutableListOf<String>()
        val refusal = PayResponse(403, "{\"error\":\"not_entitled\"}")

        val got = chain(log, refusal, PayResponse(200, "never")).send(request)

        assertSame(refusal, got)
        assertEquals(listOf("route0"), log)
    }

    @Test
    fun `when no route reaches it there is no answer`() = runTest {
        val log = mutableListOf<String>()

        assertNull(chain(log, null, null).send(request))
        assertEquals(2, log.size)
    }

    @Test
    fun `the keys document comes from the next route when the first is slow`() = runTest {
        val document = PayResponse(200, "keys")
        val slow = PayRoute {
            delay(150_000)
            null
        }

        assertSame(document, PayHttp { listOf(slow, PayRoute { document }) }.sendFirst(request, headMs = 12_000))
        assertEquals(12_000L, currentTime)
        assertNull(PayHttp { listOf(PayRoute { PayResponse(502, "") }, PayRoute { null }) }.sendFirst(request))
    }
}
