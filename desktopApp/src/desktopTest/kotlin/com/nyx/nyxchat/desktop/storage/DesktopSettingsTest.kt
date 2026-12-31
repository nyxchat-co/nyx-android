package com.nyx.nyxchat.desktop.storage

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopSettingsTest {
    private val directory = Files.createTempDirectory("nyx-settings").toFile()
    private val file = File(directory, "desktop_prefs.enc")

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private val written = mutableListOf<EncryptedFileKeyValueStore>()

    private fun settings() = DesktopSettings(EncryptedFileKeyValueStore(file, FixedKeys(1)).also { written += it })

    private fun settled() = written.forEach { it.awaitWrites() }

    @Test
    fun `close to tray is on and autostart is off until chosen`() {
        assertTrue(settings().closeToTray)
        assertFalse(settings().autostart)
    }

    @Test
    fun `a choice is kept for the next start`() {
        settings().closeToTray = false
        settled()

        assertFalse(settings().closeToTray)
        assertFalse(settings().autostart)

        settings().autostart = true
        settled()

        assertTrue(settings().autostart)
        assertFalse(settings().closeToTray)
    }

    @Test
    fun `a file that does not open counts as nothing dismissed and is left as it is`() {
        val unreadable = ByteArray(64)
        file.writeBytes(unreadable)
        val settings = settings()

        assertEquals(0, settings.dismissedVersionCode())
        settings.dismiss(101)
        settled()

        assertContentEquals(unreadable, file.readBytes())
    }

    @Test
    fun `a dismissed update is kept for the next start and never lowered`() {
        settings().dismiss(101)
        settled()

        settings().dismiss(100)
        settled()

        assertEquals(101, settings().dismissedVersionCode())
    }
}
