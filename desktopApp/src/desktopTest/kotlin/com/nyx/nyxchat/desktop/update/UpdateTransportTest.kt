package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.BuildConfig
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class UpdateTransportTest {
    private val mediator = FakeMediator().apply { files["desktop.json"] = "{}".toByteArray() }

    @AfterTest
    fun tearDown() = mediator.close()

    private fun assertNamesNothingOfThisBuild(asked: Asked) {
        assertNull(asked.query)
        val sent = asked.path + asked.headers.filterKeys { it != "host" }.values.joinToString()
        assertFalse(BuildConfig.VERSION_NAME in sent, sent)
        assertFalse(BuildConfig.VERSION_CODE.toString() in sent, sent)
    }

    @Test
    fun `over Tor a request goes by the updater's own key, which it gives back`() = runTest {
        mediator.overTor = true
        val transport = mediator.transport()

        transport.get("/update/v1/desktop.json") { it.code }
        transport.release()

        assertEquals(listOf("nyx-update"), mediator.torKeys)
        assertEquals(listOf("nyx-update"), mediator.released)
        val asked = mediator.asked.single()
        assertEquals("/update/v1/desktop.json", asked.path)
        assertNamesNothingOfThisBuild(asked)
    }

    @Test
    fun `on Standard a request carries the fixed agent and nothing of this build`() = runTest {
        mediator.transport().get("/update/v1/desktop.json", 0L..1L) { it.code }

        val asked = mediator.asked.single()
        assertEquals("nyx", asked.headers["user-agent"])
        assertEquals("bytes=0-1", asked.range)
        assertNamesNothingOfThisBuild(asked)
        assertEquals(emptyList(), mediator.torKeys)
    }

    @Test
    fun `a redirect is an answer and is not followed`() = runTest {
        mediator.instead = { exchange ->
            exchange.responseHeaders.add("Location", "/elsewhere")
            exchange.sendResponseHeaders(302, -1)
            true
        }

        assertEquals(302, mediator.transport().get("/update/v1/desktop.json") { it.code })
        assertEquals(1, mediator.asked.size)
    }

    @Test
    fun `the next onion host is asked when one gives no answer`() = runTest {
        mediator.overTor = true
        var dropped = false
        mediator.instead = {
            val first = !dropped
            dropped = true
            // Closed with no status line: the client has no answer
            first
        }

        assertEquals(200, mediator.transport(listOf("first.onion", "second.onion")).get("/update/v1/desktop.json") { it.code })
        assertEquals(2, mediator.asked.size)
    }
}
