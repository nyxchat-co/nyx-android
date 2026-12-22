package com.nyx.nyxchat.constants

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Navia's `validate_storage_category` and `validate_storage_key` accept `[A-Za-z0-9_-]`, a
 * category of at most 64 characters and a key of at most 255. A probe name outside that rule
 * would make every probe read fail with a ValidationException, which `WebSocketManager` reads as
 * a store that is down, so no frame would ever reach the unpack cap and the failure would show
 * only as a warning in the log.
 */
class StoreProbeConstantsTest {

    private val storageName = Regex("[A-Za-z0-9_-]+")

    @Test
    fun `should keep the store probe category within navia's storage name rule`() {
        val category = AppConstants.WebSocket.STORE_PROBE_CATEGORY
        assertTrue(storageName.matches(category))
        assertTrue(category.length in 1..64)
    }

    @Test
    fun `should keep the store probe key within navia's storage name rule`() {
        val key = AppConstants.WebSocket.STORE_PROBE_KEY
        assertTrue(storageName.matches(key))
        assertTrue(key.length in 1..255)
    }
}
