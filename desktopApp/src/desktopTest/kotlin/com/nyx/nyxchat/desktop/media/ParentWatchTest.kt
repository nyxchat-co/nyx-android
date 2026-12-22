package com.nyx.nyxchat.desktop.media

import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParentWatchTest {
    @Test
    fun `should end the video child with a failure when the input its parent holds closes, and not before`() {
        val parent = PipedOutputStream()
        val halted = CountDownLatch(1)
        val status = AtomicInteger(-1)

        haltWhenClosed(PipedInputStream(parent)) {
            status.set(it)
            halted.countDown()
        }
        parent.write(1)
        assertTrue(!halted.await(300, TimeUnit.MILLISECONDS))
        parent.close()

        assertTrue(halted.await(10, TimeUnit.SECONDS))
        assertEquals(2, status.get())
    }
}
