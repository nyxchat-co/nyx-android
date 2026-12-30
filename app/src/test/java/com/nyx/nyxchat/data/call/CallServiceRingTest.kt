package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Looper
import android.os.Vibrator
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.call.model.LivePeers
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowService
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

/** The notification the service holds the foreground with while a call rings, and the ring of the app itself beside it. */
// Before Android 14: Robolectric has no switch for the full-screen intent permission, whose check is the platform's own
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [Build.VERSION_CODES.TIRAMISU])
class CallServiceRingTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val tone: Ringtone = mock()
    private lateinit var tones: MockedStatic<RingtoneManager>

    private val ongoing = NotificationChannelSpec.CALLS_ONGOING.id
    private val loud = NotificationChannelSpec.CALLS_INCOMING.id
    private val silent = NotificationChannelSpec.CALLS_INCOMING_SILENT.id

    @Before
    fun setUp() {
        NotificationChannelRegistry(app, AppLanguageStrings(app)).register()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        tones = Mockito.mockStatic(RingtoneManager::class.java)
        tones.`when`<Ringtone> { RingtoneManager.getRingtone(any(), anyOrNull()) }.thenReturn(tone)
    }

    @After
    fun tearDown() = tones.close()

    /**
     * The surface, the service and the group ring as the app has them, with a service that starts at once unless [refused], and then goes
     * foreground unless [noForeground].
     */
    private inner class Phone(refused: Boolean = false, private val noForeground: Boolean = false) {
        private val context = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName {
                if (refused) throw IllegalStateException("not allowed from the background")
                gone()
                if (controller == null) controller = started()
                controller?.startCommand(0, 0)
                return ComponentName(app, CallService::class.java)
            }
        }
        var controller: ServiceController<CallService>? = null
        val ringer = CallRinger(app)
        val notifications = spy(CallNotifications(app, AppLanguageStrings(app), NotificationIntents(app)))
        val call = MutableStateFlow(CallState())
        private val calls: CallRuntime = mock {
            on { state } doReturn call
            on { controls } doReturn MutableStateFlow(CallControls())
        }
        val engagement = CallEngagement()
        val telecom: TelecomCallAdapter = mock()
        val offer: LockScreenCallsPrompt = mock()
        private val hiddenRings = HiddenRings(app, ringer, offer) { calls }
        private val presenter = RingPresenter(context, { notifications }, ringer, hiddenRings, engagement)
        val surface: AndroidCallSurface = AndroidCallSurface(context, { notifications }, { error("no socket for a ring") }, presenter, engagement, offer, mock())
        val group: GroupCallRingNotifier = GroupCallRingNotifier(context, notifications, presenter) { calls }

        private fun started(): ServiceController<CallService> = Robolectric.buildService(CallService::class.java).also {
            it.get().let { service ->
                service.runtime = dagger.Lazy { calls }
                service.notifications = notifications
                service.ringer = ringer
                service.telecom = telecom
                service.engagement = engagement
                service.presenter = presenter
                if (noForeground) shadowOf(service).setThrowInStartForeground(SecurityException("no type is allowed"))
            }
        }

        fun restarted(notification: Notification): CallService {
            manager.cancelAll()
            return started().get().also { it.startForeground(CallNotifications.QUIET_RING_FOREGROUND_ID, notification) }
        }

        fun rings(phase: CallPhase, muted: Boolean = false, hidden: Boolean = false) {
            val view = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.GENERIC, null, null, null, null, null, false, muted = muted)
            call.value = CallState(phase, call = view, livePeers = LivePeers(listOf(CallPeer("c", "did:peer:2.us", "did:peer:2.them", hidden = hidden))))
            follow()
        }

        /** As the runtime does with each state. */
        fun follow() {
            surface.follow(call.value)
            settle()
        }

        fun screen(shows: Boolean) {
            surface.setScreenVisible(shows)
            follow()
        }

        fun settle() {
            shadowOf(Looper.getMainLooper()).idle()
            gone()
        }

        /** The system destroys a service that stopped itself. */
        private fun gone() {
            controller?.takeIf { shadowOf(it.get()).isStoppedBySelf }?.let {
                it.destroy()
                controller = null
            }
        }

        val vibrates get() = shadowOf(app.getSystemService(Vibrator::class.java)).isVibrating
        val shown: Notification? get() = manager.activeNotifications.also { assertTrue("one at a time", it.size <= 1) }.firstOrNull()?.notification

        fun assertSilent(case: String) {
            assertFalse(case, vibrates)
            assertEquals(case, null, shown?.takeIf { it.channelId == loud })
        }
    }

    @Test
    fun `the ring that waits for its screen, the loud one and the one under the screen follow each other as new notifications, one at a time`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        ShadowSettings.setCanDrawOverlays(true)
        val phone = Phone()
        phone.call.value = CallState(CallPhase.RINGING)
        val steps = listOf<Triple<String, String, () -> Unit>>(
            Triple("its screen is opening", ongoing) { phone.follow() },
            Triple("the screen did not show", loud) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CallRinger.LAUNCH_TIMEOUT_MS)) },
            Triple("the screen shows after all", ongoing) { phone.screen(true) },
            Triple("the screen went", loud) { phone.screen(false) },
        )
        var before: Int? = null
        steps.forEach { (step, channel, change) ->
            change()

            val shown = manager.activeNotifications.single()
            assertEquals(step, channel, shown.notification.channelId)
            assertEquals(step, channel == loud, shown.notification.fullScreenIntent != null)
            assertTrue("$step: a new notification", shown.id != before)
            val service = shadowOf(phone.controller!!.get())
            assertEquals(step, shown.id, service.lastForegroundNotificationId)
            assertFalse(step, service.isForegroundStopped)
            before = shown.id
        }

        phone.call.value = CallState(CallPhase.IDLE)
        phone.settle()
        assertTrue(manager.activeNotifications.isEmpty())
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    fun `a loud ring is posted once, with the service, without it and for a group call, however often it is raised`() {
        for (refused in listOf(false, true)) {
            val phone = Phone(refused)
            phone.rings(CallPhase.PENDING_UNLOCK)
            phone.rings(CallPhase.RINGING)
            phone.surface.raiseNewRing(aloud = true)
            phone.settle()
            assertEquals(loud, phone.shown?.channelId)
            verify(phone.notifications, times(1)).incoming(any(), any(), anyOrNull(), any(), any())
            phone.rings(CallPhase.ENDED)
        }

        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        ShadowSettings.setCanDrawOverlays(true)
        val phone = Phone()
        phone.group.ring(groupCall("c"))
        phone.group.screenShows("c", true)
        phone.group.screenShows("c", false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CallRinger.LAUNCH_TIMEOUT_MS))
        ShadowSettings.setCanDrawOverlays(false)
        assertEquals(loud, phone.shown?.channelId)
        verify(phone.notifications, times(1)).incomingGroup(any(), any(), any())
    }

    @Test
    fun `a group ring beside a one-to-one ring keeps a notification of its own, is quiet once that is answered and takes the service back`() {
        ShadowBuild.setManufacturer("OnePlus")
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val phone = Phone()
        fun shown() = manager.activeNotifications.map { it.notification.channelId }.sorted()

        phone.rings(CallPhase.RINGING)
        phone.group.ring(groupCall("c"))
        phone.settle()
        assertEquals(listOf(silent, silent), shown())

        phone.rings(CallPhase.ACTIVE)
        assertEquals(listOf(silent, ongoing), shown())
        assertFalse(phone.vibrates)

        phone.call.value = CallState(CallPhase.IDLE)
        phone.follow()
        assertEquals(listOf(silent), shown())
        assertTrue(phone.vibrates)

        phone.group.stop("c")
        phone.settle()
        assertEquals(emptyList<String>(), shown())
        assertFalse(phone.vibrates)
    }

    @Test
    fun `a group call joined over a one-to-one ring keeps the ongoing notification, silent`() {
        val phone = Phone()
        phone.rings(CallPhase.RINGING)
        clearInvocations(phone.telecom)

        phone.engagement.setGroup(true)
        phone.surface.hostGroupCall()
        phone.settle()
        // Telecom has the group call: a ring followed now would take its place there
        verify(phone.telecom, never()).follow(any())

        val call = checkNotNull(phone.shown)
        assertEquals(ongoing, call.channelId)
        assertNull(call.fullScreenIntent)
        assertEquals("its Hang up leaves the group call", GroupCallNotificationReceiver::class.java.name, shadowOf(call.actions.single().actionIntent).savedIntent.component?.className)

        // The ring still stands once the call is left
        phone.engagement.setGroup(false)
        phone.settle()
        assertEquals(loud, phone.shown?.channelId)
        phone.rings(CallPhase.ENDED)
    }

    /** A start that this service has not seen yet overtakes the stop. */
    @Implements(Service::class)
    class OvertakenService : ShadowService() {
        @Implementation
        override fun stopSelfResult(id: Int) = false
    }

    @Test
    @Config(shadows = [OvertakenService::class])
    fun `a stop that a later start overtook leaves the service in the foreground`() {
        val phone = Phone()
        phone.rings(CallPhase.RINGING)
        val service = shadowOf(checkNotNull(phone.controller).get())

        phone.call.value = CallState(CallPhase.ENDED)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(service.isForegroundStopped)
    }

    @Test
    fun `the service stops only the starts it has seen`() {
        val phone = Phone()
        phone.rings(CallPhase.RINGING)
        val controller = checkNotNull(phone.controller)
        controller.startCommand(0, 7)

        // Not through the helper, which destroys the service that stopped itself
        phone.call.value = CallState(CallPhase.ENDED)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(7, shadowOf(controller.get()).stopSelfResultId)
    }

    @Test
    fun `a ring counts as hidden once it rang on a locked ColorOS phone with no screen, and nothing the person chose explains it`() {
        class Case(val name: String, val hidden: Boolean, val maker: String = "OnePlus", val locked: Boolean = true, val filter: Int = NotificationManager.INTERRUPTION_FILTER_ALL, val ring: (Phone) -> Unit = { it.rings(CallPhase.RINGING) }, val then: (Phone) -> Unit = {})
        val group: (Phone) -> Unit = { it.group.ring(groupCall("c")) }
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        listOf(
            Case("one-to-one", true),
            Case("from a push, before its call is read", true, ring = { it.rings(CallPhase.PENDING_UNLOCK) }),
            Case("group", true, ring = group),
            Case("another phone", false, maker = "Google"),
            Case("unlocked", false, locked = false),
            Case("unlocked while it rang", false, then = { keyguard.setKeyguardLocked(false) }),
            Case("Do Not Disturb", false, filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY),
            Case("muted", false, ring = { it.rings(CallPhase.RINGING, muted = true) }),
            Case("hidden chat", false, ring = { it.rings(CallPhase.RINGING, hidden = true) }),
            Case("its screen came up", false, then = { it.screen(true) }),
            Case("its screen came up and went", false, then = {
                it.screen(true)
                it.screen(false)
            }),
            Case("the group's screen came up and went", false, ring = group, then = {
                it.group.screenShows("c", true)
                it.group.screenShows("c", false)
            }),
            Case("over before", false, then = { it.rings(CallPhase.ENDED) }),
            Case("the group's over before", false, ring = group, then = { it.group.stop("c") }),
        ).forEach { case ->
            ShadowBuild.setManufacturer(case.maker)
            keyguard.setKeyguardLocked(case.locked)
            manager.setInterruptionFilter(case.filter)
            val phone = Phone()

            case.ring(phone)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(HiddenRings.NOTICE_MS - 1))
            verify(phone.offer, never()).onHiddenRing()
            case.then(phone)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))

            verify(phone.offer, times(if (case.hidden) 1 else 0).description(case.name)).onHiddenRing()
            phone.rings(CallPhase.ENDED)
            phone.group.stop("c")
            phone.settle()
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
    fun `a ring does not count as hidden while full-screen calls are off for the app`() {
        ShadowBuild.setManufacturer("OnePlus")
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        val phone = Phone()
        assertFalse(phone.ringer.mayUseFullScreen())

        phone.rings(CallPhase.RINGING)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(HiddenRings.NOTICE_MS))

        verify(phone.offer, never()).onHiddenRing()
    }

    @Test
    fun `a window swiped away ends no ring and no call, and what a killed process left on the screen goes`() {
        val hosted = mapOf<String, (Phone) -> Unit>(
            "ring" to { it.rings(CallPhase.RINGING) },
            "call" to { it.rings(CallPhase.ACTIVE) },
            "group ring" to { phone ->
                phone.group.ring(groupCall("c"))
                phone.settle()
            },
        )
        hosted.forEach { (what, begins) ->
            ShadowBuild.setManufacturer("OnePlus")
            val before = Phone()
            begins(before)
            val left = checkNotNull(before.shown)

            before.controller!!.get().onTaskRemoved(Intent())
            before.settle()
            assertEquals("the $what goes on", left.channelId, before.shown?.channelId)

            // The system shows the old notification again under the new service, and gives it the swipe but no start
            val after = Phone()
            val service = after.restarted(left)
            assertEquals(left.channelId, after.shown?.channelId)
            service.onTaskRemoved(Intent())
            assertEquals("the $what is gone", null, after.shown)
            assertTrue(what, shadowOf(service).isStoppedBySelf)

            before.rings(CallPhase.ENDED)
            before.group.stop("c")
            before.settle()
        }
    }

    private fun groupCall(id: String): GroupCall = System.currentTimeMillis().let { GroupCall(id, "g", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), it, it, null, ownStart = false, joinedAtMs = null) }

    @Test
    fun `on a ColorOS phone the app rings beside a silent notification, once from the ring to its answer, whatever the screen does`() {
        ShadowBuild.setManufacturer("OnePlus")
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val phone = Phone()

        phone.rings(CallPhase.PENDING_UNLOCK)
        assertEquals(silent, phone.shown?.channelId)
        assertNotNull(phone.shown?.fullScreenIntent)
        assertTrue(phone.vibrates)

        phone.rings(CallPhase.RINGING)
        for (shows in listOf(true, false, true)) {
            phone.screen(shows)
            assertEquals(if (shows) ongoing else silent, phone.shown?.channelId)
            assertTrue(phone.vibrates)
        }
        verify(tone, times(1)).play()
        verify(tone, times(0)).stop()

        phone.rings(CallPhase.ACCEPTING)
        assertFalse(phone.vibrates)
        verify(tone, times(1)).stop()
    }

    @Test
    fun `the app's own ring ends with the call, a mute and Do Not Disturb, and does not come back for the same call`() {
        ShadowBuild.setManufacturer("OnePlus")
        val ends = mapOf<String, (Phone) -> Unit>(
            "declined or cancelled" to { it.call.value = CallState(CallPhase.ENDED) },
            "taken by a group call" to { it.call.value = CallState(CallPhase.IDLE) },
            "answered, for the PIN" to { it.rings(CallPhase.UNLOCKING) },
            "its chat is muted" to { it.rings(CallPhase.RINGING, muted = true) },
            "Do Not Disturb" to {
                manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                it.follow()
            },
        )
        ends.forEach { (end, happens) ->
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            val phone = Phone()
            phone.rings(CallPhase.RINGING)
            assertTrue(end, phone.vibrates)

            happens(phone)
            phone.settle()
            phone.assertSilent(end)

            phone.follow()
            phone.assertSilent("$end, raised again")
            phone.call.value = CallState(CallPhase.IDLE)
            phone.follow()
        }
    }

    @Test
    fun `who rings follows the phone, the service, the ringer switch, the mute, Do Not Disturb and the ring's channel`() {
        class Case(val name: String, val channel: String, val vibrates: Boolean, val plays: Boolean, val maker: String = "OnePlus", val mode: Int = AudioManager.RINGER_MODE_NORMAL, val muted: Boolean = false, val filter: Int = NotificationManager.INTERRUPTION_FILTER_ALL, val refused: Boolean = false, val importance: Int = NotificationManager.IMPORTANCE_HIGH)
        listOf(
            Case("normal", silent, vibrates = true, plays = true),
            Case("vibrate", silent, vibrates = true, plays = false, mode = AudioManager.RINGER_MODE_VIBRATE),
            Case("silent", silent, vibrates = false, plays = false, mode = AudioManager.RINGER_MODE_SILENT),
            Case("muted", silent, vibrates = false, plays = false, muted = true),
            Case("Do Not Disturb", silent, vibrates = false, plays = false, filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY),
            Case("no service", loud, vibrates = false, plays = false, refused = true),
            Case("the person turned the channel's sound off", loud, vibrates = false, plays = false, importance = NotificationManager.IMPORTANCE_LOW),
            Case("another phone", loud, vibrates = false, plays = false, maker = "Google"),
        ).forEach { case ->
            Mockito.clearInvocations(tone)
            ShadowBuild.setManufacturer(case.maker)
            audio.ringerMode = case.mode
            manager.setInterruptionFilter(case.filter)
            manager.getNotificationChannel(loud).importance = case.importance
            val phone = Phone(case.refused)

            phone.rings(CallPhase.RINGING, case.muted)

            assertEquals(case.name, case.channel, phone.shown?.channelId)
            assertEquals(case.name, case.vibrates, phone.vibrates)
            verify(tone, times(if (case.plays) 1 else 0)).play()
            phone.rings(CallPhase.ENDED)
            assertEquals(case.name, null, phone.shown)
        }
    }

    @Test
    fun `a ring the service could not go foreground for leaves Telecom to the call that goes on`() {
        val phone = Phone(noForeground = true)

        phone.rings(CallPhase.RINGING)

        assertEquals("the service has gone", null, phone.controller)
        verify(phone.telecom, never()).end()
    }

    @Test
    fun `a group call rings the same way, from the service until its screen shows and again when that goes`() {
        ShadowBuild.setManufacturer("OnePlus")
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val phone = Phone()

        phone.group.ring(groupCall("c"))
        phone.settle()
        assertEquals(silent, phone.shown?.channelId)
        assertNotNull(phone.shown?.fullScreenIntent)
        assertTrue(phone.vibrates)

        phone.group.screenShows("c", true)
        phone.settle()
        assertEquals(null, phone.shown)
        assertEquals("the service has gone", null, phone.controller)
        assertTrue(phone.vibrates)

        phone.group.screenShows("c", false)
        phone.settle()
        assertEquals(silent, phone.shown?.channelId)
        verify(tone, times(1)).play()

        phone.group.ring(groupCall("second"))
        phone.group.stop("c")
        phone.settle()
        assertEquals("the other one rings on", silent, phone.shown?.channelId)
        assertTrue(phone.vibrates)

        phone.group.stop("second")
        phone.settle()
        assertEquals(null, phone.shown)
        assertFalse(phone.vibrates)

        val refused = Phone(refused = true)
        refused.group.ring(groupCall("c"))
        assertEquals(loud, refused.shown?.channelId)
        assertFalse(refused.vibrates)
    }
}
