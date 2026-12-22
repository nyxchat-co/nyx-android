package com.nyx.nyxchat.data.security

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.UriPermission
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.push.FakeUnifiedPushGateway
import com.nyx.nyxchat.data.schedule.AndroidScheduledSendAlarm
import com.nyx.nyxchat.domain.message.schedule.ScheduledSendAlarm
import com.nyx.nyxchat.domain.reminder.ReminderWipe
import com.nyx.nyxchat.domain.security.AppLockAlarm
import com.nyx.nyxchat.domain.security.PresenceAlarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * What the duress erase clears outside the app's own files: notifications, scheduled jobs, the lock
 * alarm and document grants, each on its own, and silently when a service is missing or throws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AndroidDeviceTracesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val alarm = RecordingAlarm()
    private val presenceAlarm = RecordingPresenceAlarm()

    private class RecordingAlarm : AppLockAlarm {
        var cancels = 0

        override fun arm(triggerAtElapsedMs: Long) = Unit

        override fun cancel() {
            cancels++
        }
    }

    private class RecordingPresenceAlarm : PresenceAlarm {
        var cancels = 0

        override fun arm(triggerAtElapsedMs: Long) = Unit

        override fun cancel() {
            cancels++
        }
    }

    private class RecordingScheduledAlarm : ScheduledSendAlarm {
        var cancels = 0
        var exactCancels = 0

        override fun arm(atEpochMs: Long) = Unit

        override fun cancel() {
            cancels++
        }

        override fun cancelExactAlarm() {
            exactCancels++
        }
    }

    private val scheduledAlarm = RecordingScheduledAlarm()
    private var reminderWipes = 0
    private val reminderWipe = ReminderWipe { reminderWipes++ }
    private val gateway = FakeUnifiedPushGateway()

    private fun postNotification(id: Int) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("test", "test", NotificationManager.IMPORTANCE_DEFAULT))
        manager.notify(id, Notification.Builder(context, "test").setSmallIcon(android.R.drawable.ic_dialog_info).build())
    }

    @Test
    fun `should cancel every notification`() {
        postNotification(1)
        postNotification(2)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertEquals(2, shadowOf(manager).size())

        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(0, shadowOf(manager).size())
    }

    @Test
    fun `should cancel every scheduled job`() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        scheduler.schedule(JobInfo.Builder(7, ComponentName(context, "com.nyx.nyxchat.Job")).setMinimumLatency(60_000).build())
        assertEquals(1, scheduler.allPendingJobs.size)

        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test
    fun `should cancel the lock alarm`() {
        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(1, alarm.cancels)
    }

    @Test
    fun `should cancel the presence alarm`() {
        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(1, presenceAlarm.cancels)
    }

    @Test
    fun `should take this install out of the push app it registered with, without a log line`() {
        gateway.saved = "io.heckel.ntfy"
        ShadowLog.clear()

        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(listOf("unregisterQuietly"), gateway.calls)
        assertEquals(null, gateway.saved)
        assertTrue("the erase logged", ShadowLog.getLogs().isEmpty())
    }

    @Test
    fun `should go on with the other traces when the push app cannot be told`() {
        gateway.failure = IllegalStateException("distributor gone")

        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(1, alarm.cancels)
        assertEquals(1, scheduledAlarm.exactCancels)
    }

    @Test
    fun `should cancel the reminder alarms so none outlives the wiped notes`() {
        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(1, reminderWipes)
    }

    @Test
    fun `should cancel the scheduled send alarm so none outlives the wiped rows, and leave its job to the job scheduler`() {
        AndroidDeviceTraces(context, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        assertEquals(1, scheduledAlarm.exactCancels)
        // cancel() also cancels the fallback job through WorkManager, which the wipe must not start
        assertEquals(0, scheduledAlarm.cancels)
    }

    @Test
    fun `should never reach the job queue of the scheduled send, which would start WorkManager`() {
        var exactCancels = 0
        var jobTouched = false
        val real = AndroidScheduledSendAlarm(
            canScheduleExact = { true },
            setExact = {},
            cancelExact = { exactCancels++ },
            enqueueJob = { jobTouched = true },
            cancelJob = { jobTouched = true },
            now = { 0 },
        )

        AndroidDeviceTraces(context, alarm, presenceAlarm, real, reminderWipe, gateway).clear()

        assertEquals(1, exactCancels)
        assertFalse("WorkManager was started by the wipe", jobTouched)
    }

    @Test
    fun `should release every document grant the app holds, with the flags it holds them with`() {
        val readOnly = grant(Uri.parse("content://docs/read"), read = true, write = false)
        val readWrite = grant(Uri.parse("content://docs/both"), read = true, write = true)
        val resolver = mock<android.content.ContentResolver> {
            on { persistedUriPermissions } doReturn listOf(readOnly, readWrite)
        }
        val traces = AndroidDeviceTraces(contextWith(resolver), alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway)

        traces.clear()

        verify(resolver).releasePersistableUriPermission(eq(readOnly.uri), eq(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
        verify(resolver).releasePersistableUriPermission(
            eq(readWrite.uri),
            eq(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION),
        )
    }

    @Test
    fun `should go on to the next grant and the next step when one throws`() {
        val first = grant(Uri.parse("content://docs/1"), read = true, write = false)
        val second = grant(Uri.parse("content://docs/2"), read = true, write = false)
        val resolver = mock<android.content.ContentResolver> {
            on { persistedUriPermissions } doReturn listOf(first, second)
            on { releasePersistableUriPermission(eq(first.uri), any()) } doThrow SecurityException("gone")
        }

        AndroidDeviceTraces(contextWith(resolver), alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        verify(resolver).releasePersistableUriPermission(eq(second.uri), any())
        assertEquals(1, alarm.cancels)
    }

    @Test
    fun `should throw nothing when a service is missing or the resolver fails`() {
        val missing = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = null

            override fun getContentResolver(): android.content.ContentResolver = mock {
                on { persistedUriPermissions } doAnswer { throw IllegalStateException("no resolver") }
            }
        }
        val traces = AndroidDeviceTraces(missing, alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway)

        traces.clear()

        assertEquals("the alarm is still cancelled", 1, alarm.cancels)
        assertFalse("no activity manager is a refusal, not an exception", traces.clearAppData())
    }

    private fun grant(uri: Uri, read: Boolean, write: Boolean): UriPermission = mock {
        on { this.uri } doReturn uri
        on { isReadPermission } doReturn read
        on { isWritePermission } doReturn write
    }

    private fun contextWith(resolver: android.content.ContentResolver): Context = object : ContextWrapper(context) {
        override fun getContentResolver(): android.content.ContentResolver = resolver
    }

    @Test
    fun `should leave a resolver that holds no grants alone`() {
        val resolver = mock<android.content.ContentResolver> {
            on { persistedUriPermissions } doReturn emptyList()
        }

        AndroidDeviceTraces(contextWith(resolver), alarm, presenceAlarm, scheduledAlarm, reminderWipe, gateway).clear()

        verify(resolver, never()).releasePersistableUriPermission(any(), any())
    }
}
