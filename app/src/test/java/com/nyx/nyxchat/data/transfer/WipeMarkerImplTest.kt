package com.nyx.nyxchat.data.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [WipeMarkerImpl] over a temp directory. */
class WipeMarkerImplTest {
    private val dir: File = Files.createTempDirectory("wipe-marker").toFile()
    private val marker = WipeMarkerImpl({ File(dir, "nested/${WipeMarkerImpl.FILE_NAME}") }, Dispatchers.Unconfined)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `the mark is set once written and gone once cleared`() = runBlocking {
        assertFalse(marker.isSet())

        marker.set()
        marker.set()
        assertTrue(marker.isSet())

        marker.clear()
        assertFalse(marker.isSet())
    }
}
