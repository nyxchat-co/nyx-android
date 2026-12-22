package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.desktop.security.DesktopPinMacKey
import com.nyx.nyxchat.desktop.security.NoDeviceSecretStore
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopReminderIndexTest {
    private val directory = Files.createTempDirectory("nyx-index").toFile()

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun open() = DesktopReminderIndex(sealedPreferences(File(directory, "reminder_index.enc"), DesktopPinMacKey(NoDeviceSecretStore)))

    @Test
    fun `entries, the mute and the explainer survive a restart`() {
        val entry = ReminderEntry("note-1", Reminder(1_000, ReminderRepeat.WEEKLY), 5_000)
        open().apply {
            put(entry)
            setMutedUntil(9_000)
            exactExplained = true
        }

        val restarted = open()

        assertEquals(listOf(entry), restarted.entries())
        assertEquals(9_000, restarted.mutedUntil())
        assertTrue(restarted.exactExplained)
    }

    @Test
    fun `remove and clear are kept too`() {
        open().apply {
            put(ReminderEntry("a", Reminder(1, ReminderRepeat.NONE), 1))
            put(ReminderEntry("b", Reminder(2, ReminderRepeat.NONE), 2))
            remove("a")
        }
        assertEquals(listOf("b"), open().entries().map { it.messageId })

        open().clear()

        assertTrue(open().entries().isEmpty())
    }
}
