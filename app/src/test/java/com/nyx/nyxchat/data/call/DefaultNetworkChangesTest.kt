package com.nyx.nyxchat.data.call

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultNetworkChangesTest {

    @Test
    fun `should take the first network as the starting point and report every different one after it`() {
        val changes = DefaultNetworkChanges()

        assertFalse("the callback's first report on registration", changes.onAvailable(1))
        assertFalse("the same network again", changes.onAvailable(1))
        assertTrue("wifi to cellular", changes.onAvailable(2))
        assertTrue("and back", changes.onAvailable(1))
    }
}
