package com.nyx.nyxchat.domain.invite

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingInviteStoreTest {

    private var now = 0L
    private val store = PendingInviteStore { now }

    @Test
    fun `an offer waits and is claimed once`() = runTest {
        store.offer("code")

        assertEquals("code", store.awaiting.first())
        assertEquals("code", store.claim("code"))
        assertNull(store.claim("code"))
        assertNull(store.awaiting.first())
    }

    @Test
    fun `cancel forgets the offer`() = runTest {
        store.offer("code")

        store.cancel()

        assertNull(store.awaiting.first())
        assertNull(store.claim("code"))
    }

    @Test
    fun `a newer offer replaces the older`() = runTest {
        store.offer("one")
        store.offer("two")

        assertEquals("two", store.claim("two"))
    }

    @Test
    fun `a claim within the hour gets the code, one after it gets nothing`() {
        store.offer("fresh")
        now = PendingInviteStore.TTL_NANOS
        assertEquals("fresh", store.claim("fresh"))

        store.offer("old")
        now += PendingInviteStore.TTL_NANOS + 1
        assertNull(store.claim("old"))
    }

    @Test
    fun `a claim for another code gets nothing and leaves the offer waiting`() = runTest {
        store.offer("shown")

        assertNull(store.claim("other"))

        assertEquals("shown", store.awaiting.first())
        assertEquals("shown", store.claim("shown"))
    }

    @Test
    fun `an offer older than the hour is not awaiting any more`() = runTest {
        store.offer("old")
        assertEquals("old", store.awaiting.first())

        now = PendingInviteStore.TTL_NANOS + 1

        assertNull(store.awaiting.first())
    }

    @Test
    fun `the same payload offered twice is announced twice`() = runTest {
        val events = mutableListOf<Unit>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { store.offered.toList(events) }

        store.offer("code")
        store.offer("code")

        assertEquals(2, events.size)
        job.cancel()
    }

    @Test
    fun `waiting is the offer as a value until the hour is up`() {
        store.offer("code")
        assertEquals("code", store.waiting())

        now = PendingInviteStore.TTL_NANOS + 1

        assertNull(store.waiting())
    }
}
