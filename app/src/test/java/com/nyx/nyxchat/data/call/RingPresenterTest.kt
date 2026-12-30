package com.nyx.nyxchat.data.call

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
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
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationChannelSpec
import com.nyx.nyxchat.ui.notification.NotificationIntents
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSettings
import java.time.Duration
import kotlin.concurrent.thread

/** What each ring shows and sounds, alone and beside another or a call that is on, and what it leaves once it is over. */
// Before Android 14: Robolectric has no switch for the full-screen intent permission, whose check is the platform's own
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, sdk = [Build.VERSION_CODES.TIRAMISU])
class RingPresenterTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)

    private val loud = NotificationChannelSpec.CALLS_INCOMING.id
    private val silent = NotificationChannelSpec.CALLS_INCOMING_SILENT.id
    private val quiet = NotificationChannelSpec.CALLS_ONGOING.id

    /** A locked phone that may draw over others, so a loud ring tries its screen. */
    @Before
    fun setUp() {
        NotificationChannelRegistry(app, AppLanguageStrings(app)).register()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        ShadowSettings.setCanDrawOverlays(true)
    }

    @After
    fun tearDown() = ShadowSettings.setCanDrawOverlays(false)

    /** The presenter on a phone whose platform refuses the call service unless [serviceStarts]. */
    private inner class Phone(serviceStarts: Boolean = false, onNotifications: () -> Unit = {}) {
        private val context = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName {
                if (!serviceStarts) throw IllegalStateException("not allowed from the background")
                return ComponentName(app, CallService::class.java)
            }
        }
        private val ringer = CallRinger(context)
        private val notifications = CallNotifications(context, AppLanguageStrings(app), NotificationIntents(context))
        val engagement = CallEngagement()
        val presenter = RingPresenter(context, { notifications.also { onNotifications() } }, ringer, HiddenRings(context, ringer, mock()) { error("not asked here") }, engagement)

        /** A one-to-one ring begins: the one before it ended. */
        fun rings(aloud: Boolean = true) {
            presenter.end()
            presenter.follow(null, aloud)
        }

        fun rings(group: String) = presenter.ringGroup(group, System.currentTimeMillis() + RING_MS, holdsScreen = false)

        /** The call service is in the foreground, under the notification [noticeFor] picks. */
        fun hosted(ringsHere: Boolean = false, engaged: Boolean = false) = presenter.hosted(rungByApp = ringsHere && !engaged && ringer.ringsItself(), noticeFor(ringsHere, presenter.heldGroup.value != null, engaged))

        fun posted(group: String): String? = manager.activeNotifications.firstOrNull { it.tag == "gcall-ring" && it.id == group.hashCode() }?.notification?.channelId

        /** As the runtime does when the call screen comes or goes. */
        fun screen(shows: Boolean, aloud: Boolean = true) {
            presenter.screenVisible(shows)
            presenter.raise(aloud)
        }

        fun waits() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CallRinger.LAUNCH_TIMEOUT_MS))

        fun doNotDisturb() = manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)

        val posted: String? get() = shadowOf(manager).getNotification(CallNotifications.RING_ID)?.channelId
        val vibrates get() = shadowOf(app.getSystemService(Vibrator::class.java)).isVibrating

        fun openedScreen(): Boolean = (shadowOf(app).nextStartedActivity != null).also { shadowOf(app).clearNextStartedActivities() }
    }

    /** What is on the phone after [does]. */
    private class Step(val does: Phone.() -> Unit, val posted: String?, val vibrates: Boolean = false, val opens: Boolean = false)

    @Test
    fun `each ring shows and sounds as its screen, its chat and the phone let it, and leaves nothing once over`() {
        val cases = mapOf(
            "waits for its screen, then rings from the notification" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({ waits() }, loud),
            ),
            "its screen is shown, hidden and shown again" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({ screen(true) }, null, vibrates = true),
                Step({ waits() }, null, vibrates = true),
                Step({ screen(false) }, loud),
                Step({ screen(true) }, null, vibrates = true),
            ),
            "a muted chat" to listOf(
                Step({ rings(aloud = false) }, silent),
                Step({ waits() }, silent),
            ),
            "muted once the chat was read, while its screen opens" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({ presenter.raise(aloud = false) }, quiet),
                Step({ waits() }, silent),
            ),
            "Do Not Disturb" to listOf(
                Step({
                    doNotDisturb()
                    rings()
                }, silent),
                Step({ waits() }, silent),
            ),
            "Do Not Disturb turned on while its screen opens" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({
                    doNotDisturb()
                    waits()
                }, silent),
            ),
            "over while its screen opens" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({ presenter.end() }, null),
                Step({ waits() }, null),
            ),
            "raised again or handed over once over" to listOf(
                Step({ rings() }, quiet, opens = true),
                Step({ presenter.end() }, null),
                Step({
                    presenter.raise(aloud = true)
                    presenter.raise(aloud = true, refusedAnswer = true)
                    presenter.hostRefused(directAloud = true)
                }, null),
            ),
        )
        cases.forEach { (name, steps) ->
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            val phone = Phone()
            steps.forEachIndexed { index, step ->
                step.does(phone)
                val case = "$name, step $index"
                assertEquals(case, step.posted, phone.posted)
                assertEquals(case, step.vibrates, phone.vibrates)
                assertEquals(case, step.opens, phone.openedScreen())
            }
            phone.presenter.end()
            assertNull(name, phone.posted)
            assertFalse(name, phone.vibrates)
        }
    }

    @Test
    fun `a ring that ends while its launch timeout runs is not posted again`() {
        var ending: Thread? = null
        lateinit var phone: Phone
        var timingOut = false
        phone = Phone(onNotifications = {
            if (timingOut && ending == null) ending = thread { phone.presenter.end() }.apply { join(JOIN_MS) }
        })
        phone.rings()

        timingOut = true
        phone.waits()
        checkNotNull(ending).join()

        assertNull(phone.posted)
    }

    @Test
    fun `a ring that replaces another is a new notification with its own timeout and lights the screen again`() {
        // No screen of its own, so the ring is the loud notification from its first post
        ShadowSettings.setCanDrawOverlays(false)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        ShadowPowerManager.clearWakeLocks()
        val phone = Phone()
        phone.rings()
        val first = shadowOf(manager).getNotification(CallNotifications.RING_ID)
        val woken = ShadowPowerManager.getLatestWakeLock()

        // The same ring raised again is left as it is: a second post would stop its sound
        phone.presenter.raise(aloud = true)
        assertSame(first, shadowOf(manager).getNotification(CallNotifications.RING_ID))
        assertSame(woken, ShadowPowerManager.getLatestWakeLock())

        phone.rings()
        val second = shadowOf(manager).getNotification(CallNotifications.RING_ID)
        assertNotSame(first, second)
        assertEquals(loud, second.channelId)
        assertEquals(CallConstants.ANSWERABLE_OFFER_AGE_MS, second.timeoutAfter)
        assertNotSame(woken, ShadowPowerManager.getLatestWakeLock())
    }

    @Test
    fun `the ring the service could not hold is the notification's until a service holds it or the ring ends`() {
        val phone = Phone(serviceStarts = true)
        phone.rings()
        assertFalse(phone.presenter.handedOver)

        phone.presenter.hostRefused(directAloud = true)
        assertTrue(phone.presenter.handedOver)
        phone.presenter.hosted(rungByApp = false, ServiceNotice.RING)
        assertFalse(phone.presenter.handedOver)

        phone.presenter.hostRefused(directAloud = true)
        phone.presenter.end()
        assertFalse(phone.presenter.handedOver)
    }

    @Test
    fun `a push ring right after another call is a new ring, and the call read for a push ring is the same one`() {
        ShadowSettings.setCanDrawOverlays(false)
        fun posted() = shadowOf(manager).getNotification(CallNotifications.RING_ID)
        val phone = Phone()
        val cases = listOf(
            // the call the state names, whether the ring is a new one
            null to true,
            CallIds.LOW_ID to false,
            CallIds.LOW_ID to false,
            CallIds.HIGH_ID to true,
            // The end between them was never seen
            null to true,
            null to false,
        )
        var before: Any? = null
        cases.forEachIndexed { step, (callId, new) ->
            phone.presenter.follow(callId, aloud = true)

            assertEquals("step $step", new, posted() !== before)
            before = posted()
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `rings beside each other and beside a call that is on keep to their own notification, and the app rings for whoever wants it`() {
        class Beside(val does: Phone.() -> Unit, val direct: String?, val group: String?, val vibrates: Boolean)
        val cases = mapOf(
            "a group ring, then a one-to-one ring" to listOf(
                Beside({ rings("g") }, null, loud, false),
                // The one-to-one ring is under the service's notification
                Beside({ rings() }, null, loud, false),
                Beside({ presenter.end() }, null, loud, false),
            ),
            "a group call joined over a one-to-one ring that the service could not hold" to listOf(
                Beside({ rings() }, loud, null, false),
                Beside({
                    engagement.setGroup(true)
                    hosted(ringsHere = true, engaged = true)
                }, null, null, false),
                // Raised or handed over while the call is on: neither shows nor sounds
                Beside({
                    presenter.raise(aloud = true)
                    presenter.hostRefused(directAloud = true)
                }, null, null, false),
                Beside({ screen(true) }, null, null, false),
                Beside({ screen(false) }, null, null, false),
                Beside({
                    engagement.setGroup(false)
                    hosted(ringsHere = true)
                }, null, null, false),
            ),
            "a one-to-one ring at its screen, covered by a group call and back" to listOf(
                Beside({
                    rings()
                    screen(true)
                }, null, null, true),
                Beside({
                    engagement.setGroup(true)
                    hosted(ringsHere = true, engaged = true)
                }, null, null, false),
                Beside({
                    screen(false)
                    screen(true)
                }, null, null, false),
                Beside({
                    engagement.setGroup(false)
                    hosted(ringsHere = true)
                }, null, null, true),
            ),
            "a call answered beside a loud group ring, which comes back when the call is over" to listOf(
                Beside({ rings("g") }, null, loud, false),
                Beside({ hosted(engaged = true) }, null, silent, false),
                Beside({
                    presenter.groupScreen("g", true)
                    presenter.groupScreen("g", false)
                }, null, silent, false),
                Beside({ presenter.release() }, null, loud, false),
            ),
            "Do Not Disturb turned on during a call leaves the group ring quiet after it" to listOf(
                Beside({ rings("g") }, null, loud, false),
                Beside({ hosted(engaged = true) }, null, silent, false),
                Beside({
                    doNotDisturb()
                    presenter.release()
                }, null, silent, false),
            ),
            "a muted ring covered by a group call comes back silent" to listOf(
                Beside({
                    rings(aloud = false)
                    screen(true, aloud = false)
                }, null, null, false),
                Beside({
                    engagement.setGroup(true)
                    hosted(ringsHere = true, engaged = true)
                }, null, null, false),
                Beside({
                    engagement.setGroup(false)
                    hosted(ringsHere = true)
                }, null, null, false),
            ),
            "Do Not Disturb turned on during a group call: the ring it covered comes back silent" to listOf(
                Beside({
                    rings()
                    screen(true)
                }, null, null, true),
                Beside({
                    engagement.setGroup(true)
                    hosted(ringsHere = true, engaged = true)
                }, null, null, false),
                Beside({
                    doNotDisturb()
                    engagement.setGroup(false)
                    hosted(ringsHere = true)
                }, null, null, false),
            ),
            "the app rings both kinds, and goes on for the one that is left" to listOf(
                Beside({
                    ShadowBuild.setManufacturer("OnePlus")
                    rings("g")
                    hosted()
                }, null, null, true),
                Beside({ screen(true) }, null, null, true),
                Beside({ rings() }, null, null, true),
                Beside({ presenter.endGroup("g") }, null, null, true),
                Beside({ presenter.end() }, null, null, false),
            ),
            "a call answered beside a group ring, which keeps a quiet notification" to listOf(
                Beside({
                    ShadowBuild.setManufacturer("OnePlus")
                    rings("g")
                    hosted()
                }, null, null, true),
                Beside({ hosted(engaged = true) }, null, silent, false),
                // Its screen comes and goes, and the service takes it up again: still nothing over the call
                Beside({
                    presenter.groupScreen("g", true)
                    presenter.groupScreen("g", false)
                    hosted(engaged = true)
                }, null, silent, false),
                Beside({ hosted() }, null, null, true),
            ),
            "two group rings and no call" to listOf(
                Beside({
                    ShadowBuild.setManufacturer("OnePlus")
                    rings("g")
                    hosted()
                    rings("second")
                }, null, null, true),
                // The service that the first ring's end left takes the other one up
                Beside({
                    presenter.endGroup("g")
                    hosted()
                }, null, null, true),
            ),
            "Do Not Disturb keeps a group ring silent" to listOf(
                Beside({
                    ShadowBuild.setManufacturer("OnePlus")
                    doNotDisturb()
                    rings("g")
                }, null, null, false),
            ),
        )
        cases.forEach { (name, steps) ->
            ShadowBuild.setManufacturer("Google")
            ShadowSettings.setCanDrawOverlays(false)
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            manager.cancelAll()
            app.getSystemService(Vibrator::class.java).cancel()
            // A service that may start, so a group ring is held by it where the app rings itself
            val serviceStarts = "one-to-one ring that the service could not hold" !in name
            val phone = Phone(serviceStarts)
            steps.forEachIndexed { index, step ->
                step.does(phone)
                val case = "$name, step $index"
                assertEquals(case, step.direct, phone.posted)
                assertEquals(case, step.group, phone.posted("g"))
                assertEquals(case, step.vibrates, phone.vibrates)
            }
            phone.presenter.end()
            listOf("g", "second").forEach(phone.presenter::endGroup)
            assertTrue(name, manager.activeNotifications.isEmpty())
            assertFalse(name, phone.vibrates)
        }
    }

    @Test
    fun `the service's notification is the call's while one is on, and otherwise the ring's`() {
        val cases = listOf(
            // a one-to-one call rings here, a group ring is held, a call is on
            listOf(false, false, false) to ServiceNotice.NONE,
            listOf(true, false, false) to ServiceNotice.RING,
            listOf(false, true, false) to ServiceNotice.GROUP_RING,
            listOf(true, true, false) to ServiceNotice.RING,
            listOf(false, false, true) to ServiceNotice.CALL,
            listOf(true, false, true) to ServiceNotice.CALL,
            listOf(false, true, true) to ServiceNotice.CALL,
            listOf(true, true, true) to ServiceNotice.CALL,
        )
        cases.forEach { (given, notice) -> assertEquals("$given", notice, noticeFor(given[0], given[1], given[2])) }
    }

    private companion object {
        const val RING_MS = 30_000L

        /** Long enough for an unguarded end to finish beside the timeout; a guarded one waits for it. */
        const val JOIN_MS = 500L
    }
}
