package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.directory.MediatorOrigin
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [MediatorEndpointRepositoryImpl]: the DID service endpoint is the mediator's
 * `https` origin, derived from the WebSocket URL and nothing else.
 */
class MediatorEndpointRepositoryImplTest {

    @Test
    fun `serves the https origin of the WebSocket URL, without its path`() {
        val origin = MediatorOrigin.fromWebSocketUrl("wss://mediator.nyxchat.co/ws")

        assertEquals("https://mediator.nyxchat.co", MediatorEndpointRepositoryImpl(MediatorOriginConfig(origin)).getServiceEndpoint())
    }

    @Test
    fun `serves nothing when the build has no mediator origin`() {
        assertNull(MediatorEndpointRepositoryImpl(MediatorOriginConfig(null)).getServiceEndpoint())
    }
}
