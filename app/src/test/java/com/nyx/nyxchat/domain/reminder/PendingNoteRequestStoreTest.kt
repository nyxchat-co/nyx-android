package com.nyx.nyxchat.domain.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingNoteRequestStoreTest {

    private var now = 0L
    private val store = PendingNoteRequestStore { now }

    @Test
    fun `should hand a parked note over once`() {
        store.offer("note-1")

        assertEquals("note-1", store.claim())
        assertNull(store.claim())
    }

    @Test
    fun `should forget a request older than an hour`() {
        store.offer("note-1")
        now += PendingNoteRequestStore.TTL_NANOS + 1

        assertNull(store.claim())
    }

    @Test
    fun `should keep the latest of two taps`() {
        store.offer("note-1")
        store.offer("note-2")

        assertEquals("note-2", store.claim())
    }
}
