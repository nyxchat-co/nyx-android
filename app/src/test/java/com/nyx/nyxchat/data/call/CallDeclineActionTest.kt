package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Application
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallDeclineActionTest {

    @Test
    fun `should decline from the notification with a broadcast that starts no activity`() {
        // Given
        val app: Application = RuntimeEnvironment.getApplication()
        val strings = AppLanguageStrings(app)
        NotificationChannelRegistry(app, strings).register()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = CallNotifications(app, strings, CallRinger(app), NotificationIntents(app))

        // When
        val ring = notifications.incoming(fullScreenAllowed = false, aloud = false)

        // Then - the CallStyle takes the decline action first, the answer action second
        val actions = ring.actions.map { requireNotNull(it.actionIntent) }
        val decline = shadowOf(actions[0])
        assertTrue(decline.isBroadcastIntent)
        assertEquals(CallDeclineReceiver.ACTION, decline.savedIntent.action)
        assertEquals(CallDeclineReceiver::class.java.name, decline.savedIntent.component?.className)
        assertTrue(shadowOf(actions[1]).isActivityIntent)
    }

    @Test
    fun `the ongoing notification opens and hangs up the call that is on, one-to-one or group`() {
        val app: Application = RuntimeEnvironment.getApplication()
        val strings = AppLanguageStrings(app)
        NotificationChannelRegistry(app, strings).register()
        val notifications = CallNotifications(app, strings, CallRinger(app), NotificationIntents(app))
        listOf(
            false to (CallActivity::class.java.name to CallActivity::class.java.name),
            true to (GroupCallActivity::class.java.name to GroupCallNotificationReceiver::class.java.name),
        ).forEach { (group, targets) ->
            val ongoing = notifications.ongoing(group)

            val hangUp = shadowOf(requireNotNull(ongoing.actions.single().actionIntent))
            assertEquals("group: $group", targets.first, shadowOf(ongoing.contentIntent).savedIntent.component?.className)
            assertEquals("group: $group", targets.second, hangUp.savedIntent.component?.className)
            assertEquals("group: $group", group, hangUp.isBroadcastIntent)
        }
    }

    @Test
    fun `the missed-call notification opens the main window, on the calls`() {
        val app: Application = RuntimeEnvironment.getApplication()
        val strings = AppLanguageStrings(app)
        NotificationChannelRegistry(app, strings).register()
        val intents = NotificationIntents(app)

        val tap = shadowOf(CallNotifications(app, strings, CallRinger(app), intents).missed().contentIntent)

        assertTrue(tap.isActivityIntent)
        assertEquals(MainActivity::class.java.name, tap.savedIntent.component?.className)
        assertEquals(NotificationRoute.CALLS, intents.routeOf(tap.savedIntent))
    }
}
