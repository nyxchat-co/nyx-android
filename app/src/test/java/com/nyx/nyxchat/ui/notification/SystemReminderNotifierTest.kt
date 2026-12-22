package com.nyx.nyxchat.ui.notification

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SystemReminderNotifierTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager = context.getSystemService(NotificationManager::class.java)
    private val intents = NotificationIntents(context)
    private val strings = AppLanguageStrings(context)
    private val notifier = SystemReminderNotifier(context, strings, intents)

    @Before
    fun setUp() {
        NotificationChannelRegistry(context, strings).register()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun `should say Reminder and Note to self and nothing else, with the app name alone on the lock screen`() {
        notifier.post("note-1", silent = false)

        val notification = posted()
        assertEquals("reminders", notification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        assertEquals("Reminder", notification.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals("Note to self", notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals("Nyx", notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(null, notification.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
    }

    @Test
    fun `should open the note when tapped, through the non-exported trampoline with no token`() {
        notifier.post("note-1", silent = false)
        notifier.post("note-2", silent = false)

        val taps = manager.activeNotifications.map { Intent(shadowOf(it.notification.contentIntent).savedIntent) }

        assertEquals(setOf("note-1", "note-2"), taps.map { NoteReminderActivity.noteOf(it.data) }.toSet())
        taps.forEach { assertEquals(NoteReminderActivity::class.java.name, it.component?.className) }
        assertEquals(2, manager.activeNotifications.map { shadowOf(it.notification.contentIntent) }.distinct().size)
    }

    @Test
    fun `should take every posted reminder out of the shade`() {
        notifier.post("note-1", silent = false)
        notifier.post("note-2", silent = false)

        notifier.cancelAll()

        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test
    fun `should alert with Do Not Disturb off and stay silent when muted or under any filter`() {
        listOf(
            Triple(NotificationManager.INTERRUPTION_FILTER_ALL, false, Notification.GROUP_ALERT_ALL),
            Triple(NotificationManager.INTERRUPTION_FILTER_ALL, true, Notification.GROUP_ALERT_SUMMARY),
            Triple(NotificationManager.INTERRUPTION_FILTER_PRIORITY, false, Notification.GROUP_ALERT_SUMMARY),
            Triple(NotificationManager.INTERRUPTION_FILTER_NONE, false, Notification.GROUP_ALERT_SUMMARY),
        ).forEach { (filter, muted, expected) ->
            manager.setInterruptionFilter(filter)
            manager.cancelAll()

            notifier.post("note-1", silent = muted)

            assertEquals("filter=$filter muted=$muted", expected, posted().groupAlertBehavior)
        }
    }

    @Test
    fun `should show a muted reminder all the same`() {
        notifier.post("note-1", silent = true)

        assertTrue(manager.activeNotifications.size == 1)
    }

    @Test
    fun `should keep one notification for each note`() {
        notifier.post("note-1", silent = false)
        notifier.post("note-2", silent = false)
        notifier.post("note-1", silent = false)

        assertEquals(2, manager.activeNotifications.size)
    }

    private fun posted(): Notification = manager.activeNotifications.single().notification
}
