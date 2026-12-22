package com.nyx.nyxchat.domain.invite

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingVerifyLinkStoreTest {

    private var now = 0L
    private val store = PendingVerifyLinkStore { now }

    @Test
    fun `an offer waits until it is cancelled`() = runTest {
        store.offer("link")
        assertEquals("link", store.awaiting.first())

        store.cancel()

        assertNull(store.awaiting.first())
    }

    @Test
    fun `a newer offer replaces the older`() = runTest {
        store.offer("one")
        store.offer("two")

        assertEquals("two", store.awaiting.first())
    }

    @Test
    fun `an offer is forgotten after the hour`() = runTest {
        store.offer("link")
        now = PendingVerifyLinkStore.TTL_NANOS
        assertEquals("link", store.awaiting.first())

        now += 1
        assertNull(store.awaiting.first())
    }
}
