package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.CallId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRoutesTest {

    private val callId = requireNotNull(CallId.parse("6f1c2b0e-8d3a-4e55-9a7b-0123456789ab"))

    @Test
    fun `the first device heard from settles the call and a signal from another device of the peer is not taken`() {
        val routes = CallRoutes()
        assertNull(routes.settledWith(callId))

        assertTrue(routes.settle(callId, "did:peer:2.EzPhone"))
        assertTrue(routes.settle(callId, "did:peer:2.EzPhone"))
        assertFalse(routes.settle(callId, "did:peer:2.EzTablet"))

        assertEquals("did:peer:2.EzPhone", routes.settledWith(callId))
    }

    @Test
    fun `an offer relay answers a dismiss once, and only on the connection it went out on`() {
        val routes = CallRoutes()
        routes.offerRelayed("relay-1", callId, connectionId = 3)

        assertNull(routes.dismissedOffer("relay-1", connectionId = 4))
        assertNull(routes.dismissedOffer("relay-2", connectionId = 3))
        assertEquals(callId, routes.dismissedOffer("relay-1", connectionId = 3))
        assertNull(routes.dismissedOffer("relay-1", connectionId = 3))
    }
}
