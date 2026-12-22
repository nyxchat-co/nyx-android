package com.nyx.nyxchat.data.reminder

import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ReminderIndexStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keystore = JcaPushKeystore()

    private fun store() = ReminderIndexStore(keystore) { folder.root }

    @Test
    fun `a fresh store is empty, and building it writes nothing`() {
        val store = store()

        assertTrue(store.entries().isEmpty())
        assertFalse(File(folder.root, "reminders").exists())
    }

    @Test
    fun `entries, the mute and the explainer flag survive a new store over the same file`() {
        val entry = ReminderEntry("a", Reminder(1_000, ReminderRepeat.MONTHLY), 2_000)
        store().apply {
            put(entry)
            put(ReminderEntry("b", Reminder(3_000, ReminderRepeat.NONE), 3_000))
            remove("b")
            setMutedUntil(9_000)
            exactExplained = true
        }

        val reopened = store()

        assertEquals(listOf(entry), reopened.entries())
        assertEquals(9_000L, reopened.mutedUntil())
        assertTrue(reopened.exactExplained)
    }

    @Test
    fun `the file holds no readable id or time`() {
        store().put(ReminderEntry("note-id-1234", Reminder(1_700_000_000_000, ReminderRepeat.NONE), 1_700_000_000_000))

        val raw = File(File(folder.root, "reminders"), "index").readBytes().toString(Charsets.ISO_8859_1)

        assertFalse(raw.contains("note-id-1234"))
        assertFalse(raw.contains("1700000000000"))
    }

    @Test
    fun `clear empties the file and the store`() {
        store().apply {
            put(ReminderEntry("a", Reminder(1_000, ReminderRepeat.NONE), 1_000))
            clear()
        }

        assertTrue(store().entries().isEmpty())
    }
}
