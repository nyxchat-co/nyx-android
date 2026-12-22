package com.nyx.nyxchat.desktop.shell

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DoNotDisturbTest {
    @Test
    fun `a Focus record in the macOS assertions is Focus, an empty list is not, no file is unknown`() {
        assertEquals(FocusState.ON, macFocus("""{"data":[{"storeAssertionRecords":[{"assertionDetails":{"x":1}}]}]}"""))
        assertEquals(FocusState.OFF, macFocus("""{"data":[{"storeAssertionRecords":[]}]}"""))
        assertEquals(FocusState.OFF, macFocus("""{"data":[{}]}"""))
        assertEquals(FocusState.UNKNOWN, macFocus(null))
    }

    @Test
    fun `Windows is quiet when notifications are not accepted and unknown without an answer`() {
        listOf(1, 2, 3, 4, 6).forEach { assertEquals(FocusState.ON, windowsFocus(it), "state $it") }
        listOf(5, 7).forEach { assertEquals(FocusState.OFF, windowsFocus(it), "state $it") }
        assertEquals(FocusState.UNKNOWN, windowsFocus(null))
    }

    @Test
    fun `Linux is quiet when either desktop says so, not quiet when one answered, unknown when none did`() {
        assertEquals(FocusState.ON, linuxFocus("false\n", "(<false>,)\n"))
        assertEquals(FocusState.ON, linuxFocus("true\n", "(<true>,)\n"))
        assertEquals(FocusState.ON, linuxFocus(null, "(<true>,)\n"))
        assertEquals(FocusState.OFF, linuxFocus("true\n", null))
        assertEquals(FocusState.OFF, linuxFocus(null, "(<false>,)\n"))
        assertEquals(FocusState.UNKNOWN, linuxFocus(null, null))
    }

    @Test
    fun `GNOME is quiet with banners off and KDE with the server inhibited`() {
        assertTrue(gnomeBannersOff("false\n"))
        assertFalse(gnomeBannersOff("true\n"))
        assertFalse(gnomeBannersOff(null))
        assertTrue(kdeInhibited("(<true>,)\n"))
        assertFalse(kdeInhibited("(<false>,)\n"))
        assertFalse(kdeInhibited(null))
    }

    @Test
    fun `a Linux whose tools are missing is unknown`() {
        assertEquals(FocusState.UNKNOWN, systemFocus("Linux", commands = { null }).state())
    }

    @Test
    fun `a macOS whose assertions cannot be read is unknown and does not throw`() {
        val home = Files.createTempDirectory("dnd-home").toFile()
        try {
            File(home, "Library/DoNotDisturb/DB/Assertions.json").mkdirs()

            assertEquals(FocusState.UNKNOWN, systemFocus("Mac OS X", home = home.path).state())
            assertEquals(FocusState.UNKNOWN, systemFocus("Mac OS X", home = File(home, "none").path).state())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test
    fun `a tool that throws is unknown too`() {
        assertEquals(FocusState.UNKNOWN, systemFocus("Linux", commands = { throw IllegalStateException("no bus") }).state())
        assertFalse(systemDoNotDisturb("Linux", commands = { throw IllegalStateException("no bus") }).active())
    }
}
