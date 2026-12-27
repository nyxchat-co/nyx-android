package com.nyx.nyxchat.ui.call

import android.app.Activity
import android.os.Looper
import android.provider.Settings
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
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.security.AppLockObserver
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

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
