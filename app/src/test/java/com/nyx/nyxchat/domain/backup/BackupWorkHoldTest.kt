package com.nyx.nyxchat.domain.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupWorkHoldTest {
    private val hold = BackupWorkHold()

    @Test
    fun `is active from the first holder until the last releases`() {
        assertFalse(hold.isActive.value)
        hold.acquire()
        hold.acquire()
        assertTrue(hold.isActive.value)
        hold.release()
        assertTrue(hold.isActive.value)
        hold.release()
        assertFalse(hold.isActive.value)
    }

    @Test
    fun `an extra release does not go below zero`() {
        hold.release()
        hold.acquire()
        assertTrue(hold.isActive.value)
    }
}
