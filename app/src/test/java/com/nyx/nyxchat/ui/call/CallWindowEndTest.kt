package com.nyx.nyxchat.ui.call

import android.app.Activity
import android.app.KeyguardManager
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.lifecycle.ViewModelProvider
import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.call.GroupCallRingNotifier
import com.nyx.nyxchat.data.gcall.GroupCallAnnouncerImpl
import com.nyx.nyxchat.data.gcall.GroupCallRuntime
import com.nyx.nyxchat.data.repository.ProfilePictureRepositoryImpl
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.call.model.LivePeers
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.PendingChatRequestStore
import com.nyx.nyxchat.ui.security.AppLockObserver
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowKeyguardManager
import javax.inject.Inject

/** When the window of a call, one-to-one or group, goes once the call is over. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class CallWindowEndTest {

    @get:Rule
    val hilt = HiltAndroidRule(this)

    private val call = MutableStateFlow(CallState())
    private val groupCall = MutableStateFlow(GroupCallState())

    private val callVideo: CallVideo = mock {
        on { remoteVideoLive } doReturn MutableStateFlow(false)
        on { localVideo } doReturn MutableStateFlow(false)
    }

    @BindValue
    val calls: CallRuntime = mock {
        on { state } doReturn call
        on { controls } doReturn MutableStateFlow(CallControls())
        on { video } doReturn callVideo
    }

    @BindValue
    val groupCalls: GroupCallRuntime = mock { on { state } doReturn groupCall }

    @BindValue
    val auth: AuthenticationStateManager = mock { on { isLocked } doReturn MutableStateFlow(true) }

    @BindValue
    val screenSecurity: ObserveScreenSecurityUseCase = mock { on { invoke() } doReturn MutableStateFlow(false) }

    // What else the windows are given reads preferences behind the Keystore, which Robolectric lacks
    @BindValue
    val lockObserver: AppLockObserver = mock()

    @BindValue
    val announcer: GroupCallAnnouncerImpl = mock()

    private val groupRings = MutableStateFlow(setOf("c"))

    @BindValue
    val ringer: GroupCallRingNotifier = mock { on { ringing } doReturn groupRings }

    @BindValue
    val pictures: ProfilePictureRepositoryImpl = mock()

    @Inject
    lateinit var chatRequests: PendingChatRequestStore

    @Before
    fun setUp() {
        hilt.inject()
        // The ring's ripples never end, and the looper would never be idle
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    private class Window(val name: String, val activity: Class<out Activity>, val ring: () -> Unit, val end: (needsSubscription: Boolean) -> Unit)

    private val windows = listOf(
        Window(
            "one-to-one",
            CallActivity::class.java,
            ring = { call.value = CallState(phase = CallPhase.RINGING) },
            end = { paid -> call.value = CallState(phase = CallPhase.ENDED, ended = CallEnded(CallOutcome.MISSED, null, CallFailure.NEEDS_SUBSCRIPTION.takeIf { paid })) },
        ),
        Window(
            "group",
            GroupCallActivity::class.java,
            ring = { groupCall.value = GroupCallState(phase = GroupCallPhase.ACTIVE) },
            end = { paid -> groupCall.value = GroupCallState(phase = GroupCallPhase.ENDED, failure = GroupCallFailure.NEEDS_SUBSCRIPTION.takeIf { paid }) },
        ),
    )

    private fun closes(window: Window, needsSubscription: Boolean = false, before: ActivityController<out Activity>.() -> Unit): Boolean {
        window.ring()
        val controller = Robolectric.buildActivity(window.activity).setup()
        controller.before()
        window.end(needsSubscription)
        shadowOf(Looper.getMainLooper()).idle()
        return controller.get().isFinishing
    }

    @Test
    fun `a call that ends while its window is hidden closes the window, but for one the paywall is for`() {
        for (window in windows) {
            assertEquals(window.name, true, closes(window) { pause().stop() })
            assertEquals(window.name, false, closes(window, needsSubscription = true) { pause().stop() })
        }
    }

    @Test
    fun `a call that ends in a window that shows, or shows again, leaves it to say so`() {
        for (window in windows) {
            assertEquals(window.name, false, closes(window) {})
            assertEquals("${window.name}, picture in picture", false, closes(window) { pause() })
            assertEquals("${window.name}, back", false, closes(window) { pause().stop().restart().start().resume() })
        }
    }

    @Test
    fun `the window of a call answered with Nyx closed opens the chat as it closes, but for one left for another app`() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        class Case(val name: String, val opens: Boolean, val stopped: Boolean, val then: ActivityController<CallActivity>.() -> Unit)
        listOf(
            Case("Back closed it early", opens = true, stopped = false) { get().onBackPressedDispatcher.onBackPressed() },
            Case("the phone was locked during the call", opens = true, stopped = true) {
                keyguard.setKeyguardLocked(true)
                pause().stop()
            },
            Case("another app is in front", opens = false, stopped = true) { pause().stop() },
        ).forEach { case ->
            keyguard.setKeyguardLocked(false)
            shadowOf(app).clearNextStartedActivities()
            val view = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.NAMED, "ana", null, null, null, null, false)
            val peers = LivePeers(listOf(CallPeer("ana", "ours", "theirs")))
            call.value = CallState(CallPhase.RINGING, view, livePeers = peers)
            val window = Robolectric.buildActivity(CallActivity::class.java).setup()
            call.value = CallState(CallPhase.ACTIVE, view.copy(connectedAtMs = 1), livePeers = peers)
            shadowOf(Looper.getMainLooper()).idle()
            val ends = { call.value = CallState(CallPhase.ENDED, ended = CallEnded(CallOutcome.ANSWERED, null, null)) }
            if (!case.stopped) ends()
            shadowOf(Looper.getMainLooper()).idle()

            window.apply(case.then)
            if (case.stopped) ends()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(case.name, true, window.get().isFinishing)
            assertEquals(case.name, "ana".takeIf { case.opens }, chatRequests.claim())
            val started = shadowOf(app).nextStartedActivity
            if (case.opens) assertEquals(case.name, MainActivity::class.java.name, started.component?.className) else assertNull(case.name, started)
        }
    }

    @Test
    @Config(shadows = [AskedKeyguard::class])
    fun `the phone's unlock is asked for with each PIN pad, the ring's and the second caller's`() {
        shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        fun view(id: CallId) = CallView(id, CallDirection.INCOMING, CallPresentation.GENERIC, null, null, null, null, null, false)
        val talking = CallState(CallPhase.ACTIVE, view(CallIds.LOW_ID), waiting = view(CallIds.MID_ID))
        listOf(
            Triple("the ring", CallState(CallPhase.UNLOCKING, view(CallIds.LOW_ID)), null),
            Triple("a second caller", talking, CallIds.MID_ID),
        ).forEach { (case, state, answered) ->
            AskedKeyguard.asked = 0
            call.value = CallState(CallPhase.ACTIVE, view(CallIds.LOW_ID))
            val window = Robolectric.buildActivity(CallActivity::class.java).setup()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("no pad", 0, AskedKeyguard.asked)

            call.value = state
            ViewModelProvider(window.get())[CallViewModel::class.java].setAnsweredSecond(answered)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(case, 1, AskedKeyguard.asked)
            window.pause().stop().destroy()
        }
    }

    @Implements(KeyguardManager::class)
    class AskedKeyguard : ShadowKeyguardManager() {
        @Implementation
        override fun requestDismissKeyguard(activity: Activity, callback: KeyguardManager.KeyguardDismissCallback?) {
            asked++
        }

        companion object {
            var asked = 0
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
    fun `the group's chat opens after a call that was answered with Nyx closed, in a window that was recreated meanwhile`() {
        whenever(lockObserver.checkLockDeadline()).thenReturn(true)
        groupCall.value = GroupCallState(GroupCallPhase.ACTIVE, callId = "c", groupId = "g")
        // The ended screen stays for a moment before the window closes, on a clock of the test's own
        val scheduler = TestCoroutineScheduler()
        val frames = BroadcastFrameClock()
        val composition = CoroutineScope(StandardTestDispatcher(scheduler) + frames)
        fun settle() = repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            Snapshot.sendApplyNotifications()
            scheduler.runCurrent()
            frames.sendFrame(scheduler.currentTime)
        }
        val recomposers = WindowRecomposerFactory { Recomposer(composition.coroutineContext).also { composition.launch { it.runRecomposeAndApplyChanges() } } }

        WindowRecomposerPolicy.withFactory(recomposers) {
            val answer = GroupCallActivity.join(RuntimeEnvironment.getApplication(), GroupCallJoin("c", GroupCallOrigin.RING))
            val window = Robolectric.buildActivity(GroupCallActivity::class.java, answer).setup()
            settle()
            window.recreate()
            settle()

            groupCall.value = GroupCallState(GroupCallPhase.ENDED, callId = "c", groupId = "g", connectedAtElapsedMs = 1)
            settle()
            scheduler.advanceTimeBy(5_000)
            settle()

            assertEquals(true, window.get().isFinishing)
        }
        composition.cancel()
        assertEquals("g", chatRequests.claim())
    }

    @Test
    fun `a group ring's window closes with its ring and when a one-to-one call begins to ring, not when one rang before it`() {
        class Case(val name: String, val before: CallPhase, val then: () -> Unit, val closes: Boolean)
        listOf(
            Case("nothing happens", CallPhase.IDLE, then = {}, closes = false),
            Case("the ring ends", CallPhase.IDLE, then = { groupRings.value = emptySet() }, closes = true),
            Case("a one-to-one call begins to ring", CallPhase.IDLE, then = { call.value = CallState(CallPhase.RINGING) }, closes = true),
            Case("one of a muted chat begins to ring", CallPhase.IDLE, then = { call.value = CallState(CallPhase.RINGING, CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.NAMED, null, null, null, null, null, false, muted = true)) }, closes = false),
            Case("one rang before", CallPhase.RINGING, then = {}, closes = false),
        ).forEach { case ->
            groupRings.value = setOf("c")
            call.value = CallState(case.before)
            val window = Robolectric.buildActivity(GroupCallActivity::class.java, GroupCallActivity.ring(RuntimeEnvironment.getApplication(), "c")).setup()
            shadowOf(Looper.getMainLooper()).idle()

            case.then()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(case.name, case.closes, window.get().isFinishing)
        }
    }

    @Test
    fun `a group ring's window says when it shows and when it is gone`() {
        val window = Robolectric.buildActivity(GroupCallActivity::class.java, GroupCallActivity.ring(RuntimeEnvironment.getApplication(), "c")).setup()
        verify(ringer).screenShows("c", true)

        window.pause().stop()
        verify(ringer).screenShows("c", false)
    }

    @Test
    fun `a window that opens over the end of the call before it stays`() {
        for (window in windows) {
            window.end(false)
            val controller = Robolectric.buildActivity(window.activity).create()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(window.name, false, controller.get().isFinishing)
        }
    }
}
