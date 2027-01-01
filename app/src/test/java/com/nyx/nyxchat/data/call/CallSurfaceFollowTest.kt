package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallConstants
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.call.CallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * What the OS is asked to show for each call state (`docs/protocols/calls.md`, "On the device"): a ring raises the ring, which
 * falls back to the notification on its own where the service may not start, an engaged call is
 * hosted by the service, and the ring is taken back once the call is answered or over.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallSurfaceFollowTest {

    private class RecordingSurface : CallSurface {
        val calls = mutableListOf<String>()

        override fun raiseRing(aloud: Boolean) {
            calls += "raiseRing(aloud=$aloud)"
        }

        override fun postMissedCall(callId: CallId?) {
            calls += "postMissedCall"
        }

        override fun hostCall() {
            calls += "hostCall"
        }

        override fun clearRing() {
            calls += "clearRing"
        }

        override fun setScreenVisible(visible: Boolean) {
            calls += "setScreenVisible($visible)"
        }

        override fun fetchCallLane() {
            calls += "fetchCallLane"
        }
    }

    /** The application as the background sees it: the platform refuses every foreground service start. */
    private class BackgroundContext(base: Application, private val manager: NotificationManager) : ContextWrapper(base) {
        override fun getSystemService(name: String): Any? = if (name == NOTIFICATION_SERVICE) manager else super.getSystemService(name)

        override fun startForegroundService(service: Intent): ComponentName = throw IllegalStateException("not allowed from the background")
    }

    @Test
    fun `should raise the ring while a call rings here, quietly after Answer, host an engaged call and clear the ring otherwise`() {
        val cases = listOf(
            CallState(CallPhase.RINGING) to listOf("raiseRing(aloud=true)"),
            CallState(CallPhase.PENDING_UNLOCK) to listOf("raiseRing(aloud=true)"),
            CallState(CallPhase.RINGING, pinRequested = true) to listOf("raiseRing(aloud=false)"),
            CallState(CallPhase.UNLOCKING) to listOf("raiseRing(aloud=false)"),
            CallState(CallPhase.FETCHING) to listOf("raiseRing(aloud=false)"),
            CallState(CallPhase.ACCEPTING) to listOf("clearRing", "hostCall"),
            CallState(CallPhase.ENDED) to listOf("clearRing"),
            CallState(CallPhase.IDLE) to listOf("clearRing"),
        )
        cases.forEach { (state, expected) ->
            val surface = RecordingSurface()

            surface.follow(state)

            assertEquals("$state", expected, surface.calls)
        }
    }

    // Before Android 14: Robolectric has no switch for the full-screen intent permission, whose check is the platform's own
    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `should open the call screen for the first raise of a loud ring on a locked phone that may draw over others, and not for a muted chat or under Do Not Disturb`() {
        val cases = listOf(
            // not muted, filter, first raise, opens
            listOf(true, NotificationManager.INTERRUPTION_FILTER_ALL, true, true),
            listOf(false, NotificationManager.INTERRUPTION_FILTER_ALL, true, false),
            listOf(true, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true, false),
            listOf(true, NotificationManager.INTERRUPTION_FILTER_ALL, false, false),
        )
        cases.forEach { (aloud, filter, firstRaise, opens) ->
            // Given
            val background = BackgroundRing()
            shadowOf(background.app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
            ShadowSettings.setCanDrawOverlays(true)
            background.manager.setInterruptionFilter(filter as Int)
            shadowOf(background.app).clearNextStartedActivities()

            // When
            val call = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.GENERIC, null, null, null, null, null, false, muted = !(aloud as Boolean))
            if (!(firstRaise as Boolean)) {
                background.surface.follow(CallState(CallPhase.RINGING, call = call))
                shadowOf(background.app).clearNextStartedActivities()
            }
            background.surface.follow(CallState(CallPhase.RINGING, call = call))

            // Then
            val started = shadowOf(background.app).nextStartedActivity
            assertEquals("aloud=$aloud filter=$filter first=$firstRaise", opens, started?.component?.className == CallActivity::class.java.name)
        }
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    fun `should open the call screen for the first raise of a loud ring while the app is open, and not for a muted chat, under Do Not Disturb or for a later raise`() {
        val cases = listOf(
            // muted, filter, first raise, opens
            listOf(false, NotificationManager.INTERRUPTION_FILTER_ALL, true, true),
            listOf(true, NotificationManager.INTERRUPTION_FILTER_ALL, true, false),
            listOf(false, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true, false),
            listOf(false, NotificationManager.INTERRUPTION_FILTER_ALL, false, false),
        )
        StartedActivities.install(RuntimeEnvironment.getApplication())
        val open = Robolectric.buildActivity(Activity::class.java).create().start()
        try {
            cases.forEach { (muted, filter, firstRaise, opens) ->
                // Given
                val ring = BackgroundRing()
                ring.manager.setInterruptionFilter(filter as Int)
                shadowOf(ring.app).clearNextStartedActivities()

                // When
                val call = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.NAMED, null, null, null, null, null, false, muted = muted as Boolean)
                if (!(firstRaise as Boolean)) {
                    ring.surface.follow(CallState(CallPhase.RINGING, call = call))
                    shadowOf(ring.app).clearNextStartedActivities()
                }
                ring.surface.follow(CallState(CallPhase.RINGING, call = call))

                // Then
                val started = shadowOf(ring.app).nextStartedActivity
                assertEquals("muted=$muted filter=$filter first=$firstRaise", opens, started?.component?.className == CallActivity::class.java.name)
            }
        } finally {
            open.stop().destroy()
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `should ring at once beside the screen it opens over the lock screen of a ColorOS phone, and after the wait elsewhere, never for a muted chat or under Do Not Disturb`() {
        val quiet = NotificationChannelSpec.CALLS_ONGOING.id
        val loud = NotificationChannelSpec.CALLS_INCOMING.id
        val silent = NotificationChannelSpec.CALLS_INCOMING_SILENT.id
        val all = NotificationManager.INTERRUPTION_FILTER_ALL
        val cases = listOf(
            // manufacturer, not muted, filter, tries its screen, channel at once, channel after the wait
            listOf("OnePlus", true, all, true, loud, loud),
            listOf("OnePlus", false, all, false, silent, silent),
            listOf("OnePlus", true, NotificationManager.INTERRUPTION_FILTER_PRIORITY, false, silent, silent),
            listOf("Google", true, all, true, quiet, loud),
        )
        cases.forEach { (manufacturer, aloud, filter, tries, atOnce) ->
            val case = "$manufacturer aloud=$aloud filter=$filter"
            ShadowBuild.setManufacturer(manufacturer as String)
            val background = BackgroundRing()
            shadowOf(background.app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
            ShadowSettings.setCanDrawOverlays(true)
            background.manager.setInterruptionFilter(filter as Int)
            shadowOf(background.app).clearNextStartedActivities()

            val call = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.GENERIC, null, null, null, null, null, false, muted = !(aloud as Boolean))
            val ringing = CallState(CallPhase.RINGING, call = call)
            background.surface.follow(ringing)

            assertEquals(case, tries, shadowOf(background.app).nextStartedActivity != null)
            assertEquals(case, atOnce, background.ring.channelId)
            assertEquals(case, atOnce == loud, background.ring.fullScreenIntent != null)

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CallRinger.LAUNCH_TIMEOUT_MS))
            assertEquals(case, if (tries as Boolean) loud else silent, background.ring.channelId)

            background.surface.setScreenVisible(true)
            background.surface.follow(ringing)
            assertTrue("$case: the screen has the ring alone", background.manager.activeNotifications.isEmpty())
            background.surface.clearRing()
        }
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `should post the loud ring anew after the quiet one of a screen that did not open`() {
        val background = BackgroundRing()
        shadowOf(background.app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        ShadowSettings.setCanDrawOverlays(true)

        background.surface.follow(CallState(CallPhase.RINGING))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CallRinger.LAUNCH_TIMEOUT_MS))

        inOrder(background.manager) {
            verify(background.manager).notify(eq(CallNotifications.RING_ID), any())
            verify(background.manager).cancel(CallNotifications.RING_ID)
            verify(background.manager).notify(eq(CallNotifications.RING_ID), any())
        }
        ShadowSettings.setCanDrawOverlays(false)
    }

    private class BackgroundRing {
        val app: Application = RuntimeEnvironment.getApplication()
        val manager: NotificationManager = spy(app.getSystemService(NotificationManager::class.java))
        val surface: AndroidCallSurface
        val presenter: RingPresenter
        val engagement = CallEngagement()

        init {
            val strings = AppLanguageStrings(app)
            NotificationChannelRegistry(app, strings).register()
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val context = BackgroundContext(app, manager)
            val ringer = CallRinger(context)
            val notifications = dagger.Lazy { CallNotifications(context, strings, NotificationIntents(context)) }
            presenter = RingPresenter(context, notifications, ringer, mock(), engagement)
            surface = AndroidCallSurface(context, notifications, { error("no socket for a ring") }, presenter, engagement, mock(), mock())
        }

        val ring: Notification get() = shadowOf(manager).getNotification(CallNotifications.RING_ID)
    }

    @Test
    fun `should post a ring the service could not host, full screen, looping and timed out, and take it back when the call ends`() {
        // Given - the app in the background, where the service may not start
        val background = BackgroundRing()

        // When - an offer over the open socket rings
        background.surface.follow(CallState(CallPhase.RINGING))

        // Then
        val ring = background.ring
        assertNotNull(ring)
        assertNotNull(ring.fullScreenIntent)
        assertTrue(ring.flags and Notification.FLAG_INSISTENT != 0)
        assertEquals(CallConstants.ANSWERABLE_OFFER_AGE_MS, ring.timeoutAfter)

        // When - the call ends
        background.surface.follow(CallState(CallPhase.ENDED))

        // Then
        assertNull(shadowOf(background.manager).getNotification(CallNotifications.RING_ID))
    }

    @Test
    fun `should ring loudly only for a chat that is not muted and with Do Not Disturb off, and otherwise silently on the silent channel with no full-screen intent`() {
        val filters = mapOf(
            "all" to NotificationManager.INTERRUPTION_FILTER_ALL,
            "priority" to NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            "alarms" to NotificationManager.INTERRUPTION_FILTER_ALARMS,
            "none" to NotificationManager.INTERRUPTION_FILTER_NONE,
        )
        for ((name, filter) in filters) {
            for (muted in listOf(false, true)) {
                // Given
                val background = BackgroundRing()
                background.manager.setInterruptionFilter(filter)

                // When
                background.surface.followRing(null, aloud = !muted)

                // Then
                val loud = name == "all" && !muted
                val ring = background.ring
                val case = "filter=$name muted=$muted"
                assertEquals(case, if (loud) NotificationChannelSpec.CALLS_INCOMING.id else NotificationChannelSpec.CALLS_INCOMING_SILENT.id, ring.channelId)
                assertEquals(case, loud, ring.flags and Notification.FLAG_INSISTENT != 0)
                // A muted chat or Do Not Disturb never lights the screen
                assertEquals(case, loud, ring.fullScreenIntent != null)
            }
        }
    }

    @Test
    fun `should post the ring the service could not host with a timeout, and take it back on clearRing`() {
        // Given - the service refused every foreground start and hands the raised ring over
        val background = BackgroundRing()

        // When
        background.surface.followRing(null, aloud = true)
        background.presenter.hostRefused(directAloud = true)

        // Then
        assertEquals(CallConstants.ANSWERABLE_OFFER_AGE_MS, background.ring.timeoutAfter)
        assertTrue(background.ring.flags and Notification.FLAG_INSISTENT != 0)

        // When
        background.surface.clearRing()

        // Then
        assertNull(shadowOf(background.manager).getNotification(CallNotifications.RING_ID))
    }

    @Test
    fun `should keep a refused group host start when a 1 to 1 ring is cleared, and retry it when a screen shows`() {
        // Given - the background refuses the group host start, and the group call is on
        val app = RuntimeEnvironment.getApplication()
        var allowed = false
        val starts = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName {
                if (!allowed) throw IllegalStateException("not allowed from the background")
                starts += service
                return ComponentName(app, CallService::class.java)
            }
        }
        val engagement = CallEngagement().apply { setGroup(true) }
        val surface = AndroidCallSurface(context, dagger.Lazy { error("unused") }, dagger.Lazy { error("unused") }, mock(), engagement, mock(), mock())
        surface.hostGroupCall()

        // When - a 1:1 call is cleared, and a screen shows with the platform now allowing the start
        surface.clearRing()
        allowed = true
        surface.retryHost()

        // Then
        assertEquals(1, starts.size)

        // When - the group call is over and a screen shows again
        engagement.setGroup(false)
        surface.retryHost()

        // Then - nothing is started for it
        assertEquals(1, starts.size)
    }

    @Test
    fun `should take a sounding ring down and post it again silently when the chat turns out to be muted`() {
        // Given - the generic push ring sounds
        val background = BackgroundRing()
        background.surface.followRing(null, aloud = true)
        assertEquals(NotificationChannelSpec.CALLS_INCOMING.id, background.ring.channelId)

        // When - the offer is unpacked and the chat is muted
        background.surface.raiseRing(aloud = false)

        // Then
        val ring = background.ring
        assertEquals(NotificationChannelSpec.CALLS_INCOMING_SILENT.id, ring.channelId)
        assertFalse(ring.flags and Notification.FLAG_INSISTENT != 0)
        assertNull(ring.fullScreenIntent)
    }

    @Test
    fun `should quiet the ring while the call screen shows and ring again from the notification when it goes`() {
        // Given - a ring in the notification shade
        val background = BackgroundRing()
        val ringing = CallState(CallPhase.RINGING)
        background.surface.follow(ringing)

        // When - the screen comes up over the ring
        background.surface.setScreenVisible(true)
        background.surface.follow(ringing)

        // Then - the background ring is taken back, and the screen rings in its place
        assertNull(shadowOf(background.manager).getNotification(CallNotifications.RING_ID))
        assertTrue(shadowOf(background.app.getSystemService(Vibrator::class.java)).isVibrating)

        // When - the screen goes while the call still rings
        background.surface.setScreenVisible(false)
        background.surface.follow(ringing)

        // Then - the heads-up and the looping ringtone are back, and the screen's ring is off
        val loud = background.ring
        assertNotNull(loud)
        assertFalse(shadowOf(background.app.getSystemService(Vibrator::class.java)).isVibrating)
        assertEquals(NotificationChannelSpec.CALLS_INCOMING.id, loud.channelId)
        assertNotNull(loud.fullScreenIntent)
        assertTrue(loud.flags and Notification.FLAG_INSISTENT != 0)
    }

    @Test
    fun `should take back only the missed call when the call log was seen`() {
        // Given - a missed call, and another call that rings
        val background = BackgroundRing()
        background.surface.postMissedCall()
        background.surface.follow(CallState(CallPhase.RINGING))

        // When
        background.surface.clearMissedCall()

        // Then
        assertEquals(listOf(CallNotifications.RING_ID), background.manager.activeNotifications.map { it.id })
    }

    @Test
    fun `should take back a missed call that another call explains, but not one that stood before it`() {
        listOf(1 to emptyList(), 2 to listOf(CallNotifications.MISSED_ID)).forEach { (posted, left) ->
            val background = BackgroundRing()
            repeat(posted) { background.surface.postMissedCall() }

            background.surface.takeBackMissedCall()

            assertEquals("posted $posted", left, background.manager.activeNotifications.map { it.id })
        }
    }

    @Test
    fun `should withdraw the missed call once every call it stands for was handled elsewhere, and keep one that stands for more`() {
        val one = CallId.random()
        val two = CallId.random()
        class Case(val name: String, val posted: List<CallId?>, val handled: List<CallId>, val stays: Boolean)
        val cases = listOf(
            Case("the one call", listOf(one), listOf(one), stays = false),
            Case("one of two", listOf(one, two), listOf(one), stays = true),
            Case("both", listOf(one, two), listOf(two, one), stays = false),
            Case("another call", listOf(one), listOf(two), stays = true),
            Case("a call never read beside it", listOf(null, one), listOf(one), stays = true),
        )

        for (case in cases) {
            val background = BackgroundRing()
            case.posted.forEach { background.surface.postMissedCall(it) }

            case.handled.forEach { background.surface.withdrawMissedCall(it) }

            assertEquals(case.name, if (case.stays) listOf(CallNotifications.MISSED_ID) else emptyList(), background.manager.activeNotifications.map { it.id })
            background.surface.clearMissedCall()
        }
    }

    @Test
    fun `should count a missed call that is gone no more, but one handed over a moment ago, and one from before this run for good`() {
        val one = CallId.random()
        val two = CallId.random()
        fun left(before: (BackgroundRing) -> Unit): List<Int> {
            val background = BackgroundRing()
            before(background)
            background.surface.postMissedCall(two)
            background.surface.withdrawMissedCall(two)
            val left = background.manager.activeNotifications.map { it.id }
            background.surface.clearMissedCall()
            return left
        }
        val dismissed = { after: Long ->
            left { background ->
                background.surface.postMissedCall(one)
                background.manager.cancel(CallNotifications.MISSED_ID)
                ShadowSystemClock.advanceBy(Duration.ofMillis(after))
            }
        }

        assertEquals("dismissed long ago", emptyList<Int>(), dismissed(2_001))
        assertEquals("handed over a moment ago", listOf(CallNotifications.MISSED_ID), dismissed(1_000))
        assertEquals("posted by the run before", listOf(CallNotifications.MISSED_ID), left { BackgroundRing().surface.postMissedCall(one) })
    }

    @Test
    fun `should not ring from the screen once the call has ended`() {
        // Given - a ring under a visible screen
        val background = BackgroundRing()
        background.surface.setScreenVisible(true)
        background.surface.follow(CallState(CallPhase.RINGING))

        // When - the call ends
        background.surface.follow(CallState(CallPhase.ENDED))

        // Then
        assertFalse(shadowOf(background.app.getSystemService(Vibrator::class.java)).isVibrating)
    }

    @Test
    fun `should turn the screen on once for a loud ring on a sleeping phone, and never for a quiet one or an awake phone`() {
        val cases = listOf(
            // interactive, aloud, filter, wakes
            listOf(false, true, NotificationManager.INTERRUPTION_FILTER_ALL, true),
            listOf(false, false, NotificationManager.INTERRUPTION_FILTER_ALL, false),
            listOf(false, true, NotificationManager.INTERRUPTION_FILTER_PRIORITY, false),
            listOf(true, true, NotificationManager.INTERRUPTION_FILTER_ALL, false),
        )
        cases.forEach { (interactive, aloud, filter, wakes) ->
            // Given
            ShadowPowerManager.clearWakeLocks()
            val background = BackgroundRing()
            shadowOf(background.app.getSystemService(PowerManager::class.java)).setIsInteractive(interactive as Boolean)
            background.manager.setInterruptionFilter(filter as Int)

            // When - the ring is raised, and raised again as the offer is read
            background.surface.followRing(null, aloud as Boolean)
            background.surface.raiseRing(aloud)

            // Then
            val wake = ShadowPowerManager.getLatestWakeLock()
            val case = "interactive=$interactive aloud=$aloud filter=$filter"
            assertEquals(case, wakes, wake != null)
            if (wake != null) assertEquals(case, 1, shadowOf(wake).timesHeld)
        }
    }
}
