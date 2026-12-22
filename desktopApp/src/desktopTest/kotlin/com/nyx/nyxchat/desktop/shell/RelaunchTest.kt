package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.security.InstanceLock
import java.io.IOException
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RelaunchTest {
    @Test
    fun `a packaged app starts again from the launcher jpackage names`() {
        val props = mapOf("jpackage.app-path" to "/Applications/Nyx.app/Contents/MacOS/Nyx")

        assertEquals(listOf("/Applications/Nyx.app/Contents/MacOS/Nyx", "--handover"), relaunchCommand(props::get, listOf("-Xmx1g")))
    }

    @Test
    fun `an app run from classes starts again on the same JVM, class path and arguments, once with the handover flag`() {
        val props = mapOf(
            "java.home" to "/jdk",
            "java.class.path" to "a.jar:b.jar",
            "sun.java.command" to "com.nyx.nyxchat.desktop.MainKt --handover --verbose",
        )

        assertEquals(
            listOf("/jdk/bin/java", "-Xmx1g", "-cp", "a.jar:b.jar", "com.nyx.nyxchat.desktop.MainKt", "--verbose", "--handover"),
            relaunchCommand(props::get, listOf("-Xmx1g")),
        )
    }

    @Test
    fun `an app run from a jar starts again with dash jar`() {
        val props = mapOf("java.home" to "/jdk", "sun.java.command" to "/opt/nyx/nyx.jar")

        assertEquals(listOf("/jdk/bin/java", "-jar", "/opt/nyx/nyx.jar", "--handover"), relaunchCommand(props::get, emptyList()))
    }

    @Test
    fun `lock and restart both start the new process and then end this one`() {
        val events = mutableListOf<String>()
        val relauncher = DesktopRelauncher({ listOf("nyx", "--handover") }, { events += "start ${it.joinToString(" ")}" }, { events += "exit" })

        relauncher.lockNow()
        relauncher.restart()

        assertEquals(listOf("start nyx --handover", "exit", "start nyx --handover", "exit"), events)
    }

    @Test
    fun `the process ends even when the new one cannot start`() {
        var exited = false
        val relauncher = DesktopRelauncher({ listOf("nyx") }, { throw IOException("no launcher") }, { exited = true })

        assertFailsWith<IOException> { relauncher.lockNow() }
        assertEquals(true, exited)
    }

    @Test
    fun `the new process takes over the data directory the moment the old one lets go`() {
        val dirs = DesktopAppDirs(Files.createTempDirectory("nyx-handover").toFile())
        val old = assertNotNull(InstanceLock.acquire(dirs))
        assertNull(InstanceLock.acquire(dirs))

        thread {
            Thread.sleep(300)
            old.close()
        }

        assertNotNull(InstanceLock.acquire(dirs, waitMillis = 5_000)).close()
        dirs.root.deleteRecursively()
    }
}
