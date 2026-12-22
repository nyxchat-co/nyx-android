package com.nyx.nyxchat.data.attachments.decode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * How a process knows it is the isolated decoder's (`docs/protocols/attachments.md`, "On the device"): the platform's
 * answer on API 28 and later, the process name below that. API 26 and 27 are modelled through the
 * API level and the name passed in, since no runtime here is that old.
 */
class IsolatedProcessTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `on API 28 and later the platform decides, whatever the name`() {
        assertTrue(IsolatedProcess.detect(28, platformIsolated = { true }) { "com.nyx.nyxchat" })
        assertFalse(IsolatedProcess.detect(34, platformIsolated = { false }) { "com.nyx.nyxchat:image_decoder" })
    }

    @Test
    fun `below API 28 the decoder's process name decides`() {
        val platform = { error("Process.isIsolated() is not public below API 28") }

        assertTrue(IsolatedProcess.detect(26, platform) { "com.nyx.nyxchat:image_decoder" })
        assertTrue(IsolatedProcess.detect(27, platform) { "com.nyx.nyxchat.debug:image_decoder" })
        assertFalse(IsolatedProcess.detect(26, platform) { "com.nyx.nyxchat" })
        assertFalse(IsolatedProcess.detect(26, platform) { "com.nyx.nyxchat:image_decoder_other" })
        assertFalse(IsolatedProcess.detect(26, platform) { null })
    }

    @Test
    fun `the process name is the cmdline up to its first NUL`() {
        assertEquals("com.nyx.nyxchat:image_decoder", IsolatedProcess.processName(cmdline("com.nyx.nyxchat:image_decoder\u0000\u0000")))
        assertEquals("com.nyx.nyxchat", IsolatedProcess.processName(cmdline("com.nyx.nyxchat")))
        assertNull(IsolatedProcess.processName(cmdline("")))
        assertNull(IsolatedProcess.processName(File(folder.root, "missing")))
    }

    private fun cmdline(content: String): File = folder.newFile().apply { writeBytes(content.toByteArray()) }
}
