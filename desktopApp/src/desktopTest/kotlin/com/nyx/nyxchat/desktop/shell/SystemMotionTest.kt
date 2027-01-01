package com.nyx.nyxchat.desktop.shell

import org.junit.Assume.assumeTrue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemMotionTest {
    @Test
    fun `GNOME with its animations off asks for less motion, and a desktop that does not answer asks for nothing`() {
        assertTrue(systemMotion("Linux") { "false\n" }.reduced())
        assertFalse(systemMotion("Linux") { "true\n" }.reduced())
        assertFalse(systemMotion("Linux") { null }.reduced())
    }

    @Test
    fun `the Mac's own setting is the one in its preferences`() {
        assumeTrue(System.getProperty("os.name").startsWith("Mac"))
        val read = ProcessBuilder("/usr/bin/defaults", "read", "com.apple.universalaccess", "reduceMotion").redirectErrorStream(true).start()
        val kept = read.inputStream.bufferedReader().readText().trim()
        assertTrue(read.waitFor(10, TimeUnit.SECONDS))

        // A Mac on which nobody touched the switch has no such key
        assertEquals(kept == "1", systemMotion("Mac OS X").reduced())
    }
}
