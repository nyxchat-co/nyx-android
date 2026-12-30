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
import com.nyx.nyxchat.data.call.RingPresenter.ScreenOpening.FIRST_RING
import com.nyx.nyxchat.data.call.RingPresenter.ScreenOpening.NEVER
import com.nyx.nyxchat.data.call.RingPresenter.ScreenOpening.REFUSED_ANSWER
import com.nyx.nyxchat.domain.call.CallConstants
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
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSettings
import java.time.Duration
import kotlin.concurrent.thread

/** What one ring shows and sounds, and what it leaves once it is over. */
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
        val presenter = RingPresenter(context, { notifications.also { onNotifications() } }, ringer, HiddenRings(context, ringer, mock()) { error("not asked here") })

        fun rings(aloud: Boolean = true) = presenter.raise(aloud, FIRST_RING)

        /** As the runtime does when the call screen comes or goes. */
        fun screen(shows: Boolean) {
            presenter.screenVisible(shows)
            presenter.raise(aloud = true, opening = NEVER)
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
                Step({ presenter.raise(aloud = false, opening = NEVER) }, quiet),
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
                    presenter.raise(aloud = true, opening = NEVER)
                    presenter.raise(aloud = true, opening = REFUSED_ANSWER)
                    presenter.handOver(aloud = true)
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
        phone.presenter.raise(aloud = true, opening = NEVER)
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

        phone.presenter.handOver(aloud = true)
        assertTrue(phone.presenter.handedOver)
        phone.presenter.hosted(rungByApp = false)
        assertFalse(phone.presenter.handedOver)

        phone.presenter.handOver(aloud = true)
        phone.presenter.end()
        assertFalse(phone.presenter.handedOver)
    }

    private companion object {
        /** Long enough for an unguarded end to finish beside the timeout; a guarded one waits for it. */
        const val JOIN_MS = 500L
    }
}
