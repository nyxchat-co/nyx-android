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

/** The lock alarm as [AlarmManager] holds it: which clock, whether it fires in Doze, one at a time, and who it goes to. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AndroidAppLockAlarmTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(AlarmManager::class.java)
    private val alarm = AndroidAppLockAlarm(context)

    @Test
    fun `should arm one wake-up alarm on the elapsed realtime clock that fires in Doze`() {
        alarm.arm(120_000L)

        val scheduled = shadowOf(manager).peekNextScheduledAlarm()
        assertNotNull(scheduled)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, scheduled!!.type)
        assertEquals(120_000L, scheduled.triggerAtMs)
        assertTrue("setAndAllowWhileIdle", scheduled.allowWhileIdle)
    }

    @Test
    fun `should replace the alarm it armed before and not add a second`() {
        alarm.arm(120_000L)
        alarm.arm(300_000L)

        assertEquals(1, shadowOf(manager).scheduledAlarms.size)
        assertEquals(300_000L, shadowOf(manager).peekNextScheduledAlarm()!!.triggerAtMs)
    }

    @Test
    fun `should cancel the alarm, and cancelling with none armed does nothing`() {
        alarm.cancel()
        alarm.arm(120_000L)
        alarm.cancel()

        assertNull(shadowOf(manager).peekNextScheduledAlarm())
    }

    @Test
    fun `should deliver the alarm to the receiver of the app by an explicit intent`() {
        alarm.arm(120_000L)

        val operation = shadowOf(shadowOf(manager).peekNextScheduledAlarm()!!.operation)
        assertTrue(operation.isBroadcastIntent)
        val intent = operation.savedIntents.single()
        assertEquals(AppLockAlarmReceiver::class.java.name, intent.component?.className)
        assertEquals(AppLockAlarmReceiver.ACTION, intent.action)
    }
}
