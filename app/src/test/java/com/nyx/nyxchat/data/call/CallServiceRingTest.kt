package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The notification the service holds the foreground with while a call rings. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallServiceRingTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)

    // Before Android 14: Robolectric has no switch for the full-screen intent permission, whose check is the platform's own
    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `the ring that waits for its screen, the loud one and the one under the screen follow each other as new notifications, one at a time`() {
        val strings = AppLanguageStrings(app)
        NotificationChannelRegistry(app, strings).register()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        val ringer = CallRinger(app)
        val call = MutableStateFlow(CallState(CallPhase.RINGING))
        val calls: CallRuntime = mock {
            on { state } doReturn call
            on { controls } doReturn MutableStateFlow(CallControls())
        }
        val controller = Robolectric.buildService(CallService::class.java)
        val service = controller.get().apply {
            runtime = dagger.Lazy { calls }
            notifications = CallNotifications(app, strings, ringer, NotificationIntents(app))
            this.ringer = ringer
            telecom = mock()
            engagement = CallEngagement()
            surface = mock()
        }
        val ongoing = NotificationChannelSpec.CALLS_ONGOING.id
        val loud = NotificationChannelSpec.CALLS_INCOMING.id
        val steps = listOf<Triple<String, String, () -> Unit>>(
            Triple("its screen is opening", ongoing) { ringer.launchedAt = SystemClock.elapsedRealtime() },
            Triple("the screen did not show", loud) { ringer.launchedAt = 0L },
            Triple("the screen shows after all", ongoing) { ringer.screenVisible = true },
            Triple("the screen went", loud) { ringer.screenVisible = false },
        )
        var before: Int? = null
        steps.forEach { (step, channel, change) ->
            change()
            controller.startCommand(0, 0)

            val shown = manager.activeNotifications.single()
            assertEquals(step, channel, shown.notification.channelId)
            assertEquals(step, channel == loud, shown.notification.fullScreenIntent != null)
            assertTrue("$step: a new notification", shown.id != before)
            assertEquals(step, shown.id, shadowOf(service).lastForegroundNotificationId)
            assertFalse(step, shadowOf(service).isForegroundStopped)
            before = shown.id
        }

        call.value = CallState(CallPhase.IDLE)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(manager.activeNotifications.isEmpty())
    }
}
