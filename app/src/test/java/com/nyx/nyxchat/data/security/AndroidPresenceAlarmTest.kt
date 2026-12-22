package com.nyx.nyxchat.data.security

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The presence alarm as [AlarmManager] holds it: elapsed-realtime clock, allow-while-idle, its own, and cancellable. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AndroidPresenceAlarmTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(AlarmManager::class.java)
    private val alarm = AndroidPresenceAlarm(context)

    @Test
    fun `should arm one inexact wake-up alarm on the elapsed realtime clock that fires in Doze`() {
        alarm.arm(120_000L)

        val scheduled = shadowOf(manager).peekNextScheduledAlarm()
        assertNotNull(scheduled)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, scheduled!!.type)
        assertEquals(120_000L, scheduled.triggerAtMs)
        assertTrue("setAndAllowWhileIdle", scheduled.allowWhileIdle)
        val intent = shadowOf(scheduled.operation).savedIntents.single()
        assertEquals(PresenceReceiver::class.java.name, intent.component?.className)
        assertEquals(PresenceReceiver.ACTION_ALARM, intent.action)
    }

    @Test
    fun `should be a different alarm from the lock alarm, and replace its own`() {
        AndroidAppLockAlarm(context).arm(60_000L)
        alarm.arm(120_000L)
        alarm.arm(300_000L)

        assertEquals(2, shadowOf(manager).scheduledAlarms.size)
    }

    @Test
    fun `should cancel the alarm, and cancelling with none armed does nothing`() {
        alarm.cancel()
        alarm.arm(120_000L)
        alarm.cancel()

        assertNull(shadowOf(manager).peekNextScheduledAlarm())
    }
}
