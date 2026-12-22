package com.nyx.nyxchat.desktop.shell

import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemSessionTest {
    @Test
    fun `macOS reports a locked console in ioreg`() {
        assertTrue(macConsoleLocked("""      "IOConsoleLocked" = Yes"""))
        assertFalse(macConsoleLocked("""      "IOConsoleLocked" = No"""))
        assertFalse(macConsoleLocked(null))
    }

    @Test
    fun `loginctl reports the locked hint`() {
        assertTrue(loginctlLocked("yes\n"))
        assertFalse(loginctlLocked("no\n"))
        assertFalse(loginctlLocked(null))
    }

    @Test
    fun `the Mac's own idle time reads as a number of milliseconds`() {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))

        assertTrue(SystemSession.of("Mac OS X").idle.idleMillis() >= 0)
    }
}
