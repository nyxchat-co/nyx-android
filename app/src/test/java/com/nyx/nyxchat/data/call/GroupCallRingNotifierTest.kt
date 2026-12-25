package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.PowerManager
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** What a ringing group call puts on the phone, and what it leaves there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupCallRingNotifierTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val strings = AppLanguageStrings(app)
    private val intents = NotificationIntents(app)
    private val ringer = CallRinger(app)
    private val calls = CallNotifications(app, strings, ringer, intents)
    private val notifier = GroupCallRingNotifier(app, calls, ringer)

    private val call get() = System.currentTimeMillis().let { GroupCall("c", "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), it, it, null, ownStart = false, joinedAtMs = null) }

    private fun shown(): List<Notification> = manager.activeNotifications.map { it.notification }

    @Before
    fun setUp() {
        NotificationChannelRegistry(app, strings).register()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
    }

    @Test
    fun `a group ring has the one-to-one ring's shape and opens the group call's own window`() {
        notifier.ring(call)

        val group = shown().single()
        val direct = calls.incoming(fullScreenAllowed = true, aloud = true)
        fun shape(ring: Notification) = listOf(ring.channelId, ring.category, ring.flags, ring.extras.getString(Notification.EXTRA_TEMPLATE), ring.actions.map { it.title.toString() }, ring.fullScreenIntent == ring.contentIntent)
        assertEquals(shape(direct), shape(group))
        assertEquals(GroupCallActivity::class.java.name, shadowOf(group.fullScreenIntent).savedIntent.component?.className)
        assertEquals(setOf("c"), notifier.ringing.value)
    }

    @Test
    fun `a ring gives way to one missed call that leads to the chats, and a later answer takes that away`() {
        notifier.ring(call)

        notifier.missed("c")

        val missed = shown().single()
        assertEquals(calls.missed().channelId, missed.channelId)
        assertEquals(NotificationRoute.CHAT_LIST, intents.routeOf(shadowOf(missed.contentIntent).savedIntent))
        assertTrue(notifier.ringing.value.isEmpty())

        notifier.stop("c")
        assertTrue(shown().isEmpty())
    }

    @Test
    fun `nothing rings or lights the screen under Do Not Disturb or with the app's notifications off`() {
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        listOf(
            { manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) },
            {
                manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                shadowOf(manager).setNotificationsEnabled(false)
            },
        ).forEach { quiet ->
            quiet()
            power.turnScreenOn(false)

            notifier.ring(call)

            assertTrue(shown().isEmpty())
            assertFalse("c" in notifier.ringing.value)
            assertNull(ShadowPowerManager.getLatestWakeLock())
        }
    }
}
