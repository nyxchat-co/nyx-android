package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationRoute
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSettings
import java.util.concurrent.TimeUnit

/** What a ringing group call puts on the phone, and what it leaves there. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupCallRingNotifierTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val strings = AppLanguageStrings(app)
    private val intents = NotificationIntents(app)
    private val ringer = CallRinger(app)
    private val calls = CallNotifications(app, strings, intents)
    private val directCall = MutableStateFlow(CallState())
    private val directCalls: CallController = mock { on { state } doReturn directCall }

    private fun presenter(context: Context = app) = RingPresenter(context, { calls }, ringer, mock(), CallEngagement())

    private fun notifier(context: Context = app, presenter: RingPresenter = presenter(context)) = GroupCallRingNotifier(context, calls, presenter) { directCalls }

    private val presenter = presenter()

    private val notifier = notifier(presenter = presenter)

    private val call get() = call("c")

    private fun call(id: String) = System.currentTimeMillis().let { GroupCall(id, "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), it, it, null, ownStart = false, joinedAtMs = null) }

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
    fun `the first ring that sounds opens its screen from the open app on an unlocked phone, and nothing opens beside another ring`() {
        class Case(val name: String, val opens: Boolean, val front: Activity? = mock(), val locked: Boolean = false, val quiet: Boolean = false, val direct: CallPhase = CallPhase.IDLE, val second: Boolean = false)
        val activities: Application = mock()
        StartedActivities.install(activities)
        val callbacks = argumentCaptor<Application.ActivityLifecycleCallbacks>().run {
            verify(activities).registerActivityLifecycleCallbacks(capture())
            firstValue
        }
        listOf(
            Case("in front", opens = true),
            Case("behind another app", opens = false, front = null),
            Case("on a locked phone", opens = false, locked = true),
            Case("under Do Not Disturb", opens = false, quiet = true),
            Case("a one-to-one call rings", opens = false, direct = CallPhase.RINGING),
            Case("the generic ring has just become this one", opens = true, front = mock<CallActivity>()),
            Case("another group call rings", opens = false, second = true),
        ).forEach { case ->
            case.front?.let(callbacks::onActivityStarted)
            shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(case.locked)
            manager.setInterruptionFilter(if (case.quiet) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
            directCall.value = CallState(case.direct)
            val notifier = notifier()
            if (case.second) notifier.ring(call("first"))
            shadowOf(app).clearNextStartedActivities()

            notifier.ring(call)

            val screen = shadowOf(app).nextStartedActivity
            assertEquals(case.name, if (case.opens) GroupCallActivity::class.java.name else null, screen?.component?.className)
            // It rings by itself when the screen it opened does not show in time
            if (case.opens) {
                assertEquals(case.name, 0, shown().size)
                shadowOf(Looper.getMainLooper()).idleFor(CallRinger.LAUNCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                assertEquals(case.name, 1, shown().size)
            }
            manager.cancelAll()
            case.front?.let(callbacks::onActivityStopped)
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `a ring over the lock screen sounds at once on a ColorOS phone, and elsewhere once its screen did not show, and never beside its screen`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        ShadowSettings.setCanDrawOverlays(true)
        for ((manufacturer, atOnce) in listOf("OnePlus" to 1, "Google" to 0)) {
            for (screenShows in listOf(true, false)) {
                ShadowBuild.setManufacturer(manufacturer)
                val background = object : ContextWrapper(app) {
                    override fun startForegroundService(service: Intent): ComponentName = throw IllegalStateException("not allowed from the background")
                }
                val notifier = notifier(background)
                shadowOf(app).clearNextStartedActivities()

                notifier.ring(call)

                assertEquals(manufacturer, GroupCallActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
                assertEquals(manufacturer, atOnce, shown().size)
                if (screenShows) notifier.screenShows("c", true)
                shadowOf(Looper.getMainLooper()).idleFor(CallRinger.LAUNCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                assertEquals("$manufacturer, screen: $screenShows", if (screenShows) 0 else 1, shown().size)
                notifier.stop("c")
            }
        }
        ShadowSettings.setCanDrawOverlays(false)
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
    fun `an answer takes away the missed call its own call left when another ring of it was answered`() {
        notifier.ring(call)
        notifier.missed("c")

        notifier.answered("c", confirmed = false)

        assertEquals(listOf("gcall-answered"), manager.activeNotifications.map { it.tag })
    }

    @Test
    fun `the ring sounds at its own screen while that shows, and in its notification before and after`() {
        val vibrator = shadowOf(app.getSystemService(Vibrator::class.java))
        fun rings() = listOf("notification".takeIf { shown().isNotEmpty() }, "screen".takeIf { vibrator.isVibrating }).filterNotNull()
        notifier.ring(call)
        assertEquals(listOf("notification"), rings())

        notifier.screenShows("c", true)
        assertEquals(listOf("screen"), rings())

        notifier.screenShows("c", false)
        assertEquals(listOf("notification"), rings())

        notifier.screenShows("c", true)
        notifier.stop("c")
        notifier.screenShows("c", false)
        assertEquals(emptyList<String>(), rings())
    }

    @Test
    fun `a ring goes on sounding at its screen when the other kind's screen closes, whichever showed first`() {
        val vibrator = shadowOf(app.getSystemService(Vibrator::class.java))

        // The one-to-one ring as the runtime raises it when its screen comes or goes
        fun direct(shows: Boolean) {
            presenter.screenVisible(shows)
            presenter.follow(null, aloud = shows)
        }
        fun group(shows: Boolean) = notifier.screenShows("c", shows)
        for ((first, second) in listOf(::direct to ::group, ::group to ::direct)) {
            notifier.ring(call)
            first(true)
            second(true)

            first(false)
            assertTrue("${second.name} still rings", vibrator.isVibrating)

            second(false)
            assertFalse("${second.name} closed", vibrator.isVibrating)
            notifier.stop("c")
        }
    }

    @Test
    @Config(sdk = [27])
    fun `a ringtone that ends is played again where it cannot loop, until the ring stops`() {
        val tone: Ringtone = mock()
        Mockito.mockStatic(RingtoneManager::class.java).use { tones ->
            tones.`when`<Ringtone> { RingtoneManager.getRingtone(any(), anyOrNull()) }.thenReturn(tone)
            ringer.ring(true)
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            verify(tone, times(3)).play()

            ringer.ring(false)
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            verify(tone, times(3)).play()
        }
    }

    @Test
    fun `a call that was answered leaves a silent way in, until its window takes it or the call ends`() {
        for (goes in listOf(notifier::stop, notifier::ended)) {
            shadowOf(app).clearNextStartedActivities()

            notifier.answered("c", confirmed = true)

            val way = shown().single()
            assertEquals(NotificationChannelSpec.CALLS_ONGOING.id, way.channelId)
            val left = shadowOf(way.contentIntent).savedIntent
            val opened = shadowOf(app).nextStartedActivity
            assertTrue(opened.filterEquals(left))
            assertEquals("only the window that opens now has the person's word on the address", listOf(true, false), listOf(opened, left).map { it.getBooleanExtra("com.nyx.nyxchat.gcall.CONFIRMED", false) })
            goes("c")
            assertTrue(shown().isEmpty())
        }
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
