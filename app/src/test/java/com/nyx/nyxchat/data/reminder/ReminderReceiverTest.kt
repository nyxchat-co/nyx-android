package com.nyx.nyxchat.data.reminder

import android.content.Intent
import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.ReminderNotifier
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import com.nyx.nyxchat.domain.reminder.Reminders
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ReminderReceiverTest {

    private val posted = mutableListOf<String>()
    private val entry = ReminderEntry("a", Reminder(1_000, ReminderRepeat.DAILY), 1_000)

    private val index = object : ReminderIndex {
        override fun entries() = listOf(entry)

        override fun put(entry: ReminderEntry) = throw IOException("disk full")

        override fun remove(messageId: String) = throw IOException("disk full")

        override fun mutedUntil() = 0L

        override fun setMutedUntil(until: Long) = Unit

        override var exactExplained = false

        override fun clear() = Unit
    }

    private val reminders = Reminders(
        repository = { throw UnsupportedOperationException() },
        index = index,
        alarm = object : ReminderAlarm {
            override fun canScheduleExact() = true

            override fun arm(messageId: String, at: Long) = Unit

            override fun cancel(messageId: String) = Unit
        },
        notifier = object : ReminderNotifier {
            override fun post(messageId: String, silent: Boolean) {
                posted += messageId
            }

            override fun cancelAll() = Unit
        },
        clock = { 2_000 },
        zone = { java.time.ZoneOffset.UTC },
    )

    @Test
    fun `should not crash when the index cannot be written during an alarm or a boot`() {
        val alarm = Intent(ReminderReceiver.ACTION).setData(Uri.fromParts(ReminderReceiver.SCHEME, "a", null))

        ReminderReceiver.dispatch(reminders, alarm)
        ReminderReceiver.dispatch(reminders, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertEquals(listOf("a"), posted)
    }
}
