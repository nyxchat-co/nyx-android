package com.nyx.nyxchat.data.attachments.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuarantineTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val os = System.getProperty("os.name")

    @Test
    fun `a file on macOS carries the quarantine attribute`() {
        assumeTrue(os.startsWith("Mac"))
        val file = folder.newFile("note.txt")

        Quarantine.mark(file)

        val attribute = ProcessBuilder("/usr/bin/xattr", "-p", "com.apple.quarantine", file.path).start().inputStream.bufferedReader().readText()
        assertTrue(attribute, attribute.startsWith("0083;"))
    }

    @Test
    fun `a file on Windows sits in the Internet zone`() {
        assumeTrue(os.startsWith("Windows"))
        val file = folder.newFile("note.txt")

        Quarantine.mark(file)

        assertTrue(File("${file.path}:Zone.Identifier").readText().contains("ZoneId=3"))
    }

    @Test
    fun `a file on Linux is left as it is`() {
        val file = folder.newFile("note.txt").apply { writeText("x") }

        Quarantine.mark(file, os = "Linux")

        assertEquals("x", file.readText())
    }
}
