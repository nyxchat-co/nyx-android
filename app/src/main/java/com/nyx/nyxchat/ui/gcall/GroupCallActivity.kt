package com.nyx.nyxchat.ui.gcall

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.ui.MainActivity
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.call.ConnectingCall
import com.nyx.nyxchat.ui.call.callBackdrop
import com.nyx.nyxchat.ui.call.closeWhenEndedUnseen
import com.nyx.nyxchat.ui.call.showOverLockScreen
import com.nyx.nyxchat.ui.components.ModalHazeWindow
import com.nyx.nyxchat.ui.notification.PendingChatRequestStore
import com.nyx.nyxchat.ui.platform.afterUnlock
import com.nyx.nyxchat.ui.security.AppLockObserver
import com.nyx.nyxchat.ui.security.LocalScreenSecurity
import com.nyx.nyxchat.ui.security.applyScreenSecurity
import com.nyx.nyxchat.ui.security.excludeFromAutofill
import com.nyx.nyxchat.ui.security.hideRecentsThumbnail
import com.nyx.nyxchat.ui.share.ShareIntake
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.applyWindowTheme
import com.nyx.nyxchat.ui.theme.nyxColorsFor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The group call's own window (`docs/protocols/group-calls.md`, "On screen"): its own task, out of the recents and, while "Screen security" is on,
 * `FLAG_SECURE`. A deliberate exception to the single-activity rule, as the 1:1 call's. Started with no extras it shows the
 * call that is on; with [EXTRA_JOIN] it joins that call first, or rings for it with [ACTION_RING]. Only the ring, which names nobody,
 * shows over the lock screen: a call that was joined does not. While the app is locked it names neither the group nor anyone in it
 * ([GroupCallViewModel.isLocked]). It is not exported.
 */
@AndroidEntryPoint
class GroupCallActivity : ComponentActivity() {

    @Inject
    lateinit var observeScreenSecurity: ObserveScreenSecurityUseCase

    @Inject
    lateinit var announcer: GroupCallAnnouncer

    @Inject
    lateinit var ringer: GroupCallRinger

    @Inject
    lateinit var directCalls: CallController

    @Inject
    lateinit var lockObserver: AppLockObserver

    @Inject
    lateinit var chatRequests: PendingChatRequestStore

    private val viewModel: GroupCallViewModel by viewModels()

    /** The join the window was started for, or null when it only shows the call that is on. */
    private var asked by mutableStateOf<GroupCallJoin?>(null)

    /** The call the window rings for, until it is answered. */
    private var rungFor by mutableStateOf<String?>(null)

    /** A join waits for the phone to be unlocked, so there is no call to show yet. */
    private var unlocking by mutableStateOf(false)

    /** The call was answered from its ring while the app had no window of its own to go back to. */
    private var answeredClosed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyWindowTheme(nyxColorsFor(ThemeMode.DARK))
        window.applyScreenSecurity(observeScreenSecurity().value)
        window.excludeFromAutofill()
        hideRecentsThumbnail()
        lifecycleScope.launch { observeScreenSecurity().collect(window::applyScreenSecurity) }
        // Only a first start joins: a recreation shows the call the first start made, or the ring while it goes on
        if (!takeRing(intent) && savedInstanceState == null && (intent.action == ACTION_RING || !startJoin(intent))) {
            finish()
            return
        }
        lifecycleScope.launch { ringer.ringing.collect { rings -> if (rungFor?.let { it !in rings } == true) finishAndRemoveTask() } }
        lifecycleScope.launch {
            // It has the screen, and this one goes on in its notification
            directCalls.state.newRingsWithSound().collect { if (rungFor != null) finishAndRemoveTask() }
        }
        lifecycleScope.launch {
            directCalls.state.filter { it.handOver.endsJoin(asked) }.collect {
                if (!viewModel.hangUp()) finishAndRemoveTask()
                asked = null
            }
        }
        // As the 1:1 call's: the paywall is asked for by the ended screen
        closeWhenEndedUnseen(viewModel.state.map { it.phase == GroupCallPhase.ENDED && it.failure != GroupCallFailure.NEEDS_SUBSCRIPTION }) {
            viewModel.dismiss()
            finishAndRemoveTask()
        }
        setContent {
            val screenSecurity by observeScreenSecurity().collectAsStateWithLifecycle()
            MyApplicationTheme(themeMode = ThemeMode.DARK) {
                CompositionLocalProvider(LocalScreenSecurity provides screenSecurity) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        ModalHazeWindow {
                            val rung = rungFor
                            when {
                                rung != null -> GroupCallRing(onDecline = { announcer.stopRing(rung) }, onAnswer = { answer(rung) })
                                unlocking -> Box(Modifier.callBackdrop()) { ConnectingCall(onHangUp = ::finishAndRemoveTask) }
                                else -> GroupCallRoot(viewModel = viewModel, join = asked, onClose = ::close)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!takeRing(intent) && intent.action != ACTION_RING) startJoin(intent)
    }

    /** Has the window ring for the call [start] names, where [ringTakesWindow] lets it. */
    private fun takeRing(start: Intent): Boolean {
        val callId = start.takeIf { it.action == ACTION_RING }?.getStringExtra(EXTRA_JOIN) ?: return false
        if (callId !in ringer.ringing.value || !ringTakesWindow(viewModel.state.value, asked)) return false
        rungFor = callId
        showOverLockScreen()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) ringer.screenShows(callId, true)
        return true
    }

    /** The call is joined once the phone is unlocked, since its window does not show over the lock screen. */
    private fun answer(callId: String) {
        afterUnlock {
            if (rungFor == callId && !takeJoin(join(this, GroupCallJoin(callId, GroupCallOrigin.RING)))) finishAndRemoveTask()
        }
    }

    /** Has the window join the call [start] names, if it names one; false when the app is locked, which joins nothing. */
    private fun takeJoin(start: Intent): Boolean {
        val join = joinOf(start) ?: return true
        rungFor = null
        showOverLockScreen(false)
        announcer.stopRing(join.callId)
        // A join needs the open session: a locked app asks for the PIN first, and the chat's strip joins after it
        if (!lockObserver.checkLockDeadline()) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        // Hung up while this window was on its way
        if (directCalls.state.value.handOver.endsJoin(join)) return false
        asked = join
        answeredClosed = join.origin == GroupCallOrigin.RING && !StartedActivities.appIsOpen
        return true
    }

    /** [takeJoin], once the phone is unlocked: Answer on the generic ring opens this window over the lock screen, where a joined call does not show. */
    private fun startJoin(start: Intent): Boolean {
        if (joinOf(start) == null || getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true) return takeJoin(start)
        unlocking = true
        showOverLockScreen()
        lifecycleScope.launch {
            // The system takes the request only from a window that shows
            withStarted {
                afterUnlock(refused = { if (rungFor == null) finishAndRemoveTask() }) {
                    unlocking = false
                    if (!takeJoin(start)) finishAndRemoveTask()
                }
            }
        }
        return true
    }

    private fun close() {
        chatAfterCall(
            viewModel.state.value,
            answeredClosed = answeredClosed && !StartedActivities.appIsOpen,
            inFront = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            phoneLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true,
        )?.let { chat ->
            // Kept in memory as a notification's chat is, so the intent names nothing, and the app's own lock comes first
            chatRequests.offer(chat)
            startActivity(ShareIntake.launchOf(this, null))
        }
        finishAndRemoveTask()
    }

    override fun onStart() {
        super.onStart()
        // A visible activity is an exemption from the background start rules: a host start the platform refused is tried again
        viewModel.onScreenVisible(true)
        rungFor?.let { ringer.screenShows(it, true) }
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        viewModel.onScreenVisible(false)
        rungFor?.let { ringer.screenShows(it, false) }
    }

    companion object {
        private const val ACTION_RING = "com.nyx.nyxchat.gcall.RING"
        private const val EXTRA_JOIN = "com.nyx.nyxchat.gcall.JOIN"
        private const val EXTRA_ORIGIN = "com.nyx.nyxchat.gcall.ORIGIN"
        private const val EXTRA_VIDEO = "com.nyx.nyxchat.gcall.VIDEO"
        private const val EXTRA_CONFIRMED = "com.nyx.nyxchat.gcall.CONFIRMED"

        /** Shows the call that is on. */
        fun intent(context: Context): Intent = Intent(context, GroupCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Rings for [callId] on the whole screen. */
        fun ring(context: Context, callId: String): Intent = intent(context).setAction(ACTION_RING).putExtra(EXTRA_JOIN, callId)

        /** Joins the call [join] names and shows it. */
        fun join(context: Context, join: GroupCallJoin): Intent = intent(context)
            .putExtra(EXTRA_JOIN, join.callId)
            .putExtra(EXTRA_ORIGIN, join.origin.name)
            .putExtra(EXTRA_VIDEO, join.video)
            .putExtra(EXTRA_CONFIRMED, join.confirmed)

        private fun joinOf(start: Intent): GroupCallJoin? {
            val callId = start.getStringExtra(EXTRA_JOIN) ?: return null
            return GroupCallJoin(
                callId,
                GroupCallOrigin.valueOf(start.getStringExtra(EXTRA_ORIGIN)!!),
                start.getBooleanExtra(EXTRA_VIDEO, false),
                start.getBooleanExtra(EXTRA_CONFIRMED, false),
            )
        }
    }
}

/** The chat to open as the window of [call] closes, or null when the person goes back to where they were: only after a call that had connected and has ended. */
internal fun chatAfterCall(call: GroupCallState, answeredClosed: Boolean, inFront: Boolean, phoneLocked: Boolean): String? = call.groupId?.takeIf { call.phase == GroupCallPhase.ENDED && call.connectedAtElapsedMs != null && answeredClosed && inFront && !phoneLocked }

/** The person hung up on the ring's own screen before this window had the call they answered there. */
private fun GroupHandOver?.endsJoin(join: GroupCallJoin?): Boolean = this?.hungUp == true && join?.origin == GroupCallOrigin.RING && join.callId == callId

/** Each 1:1 ring that begins to sound from now on. One of a muted chat opens no screen. */
internal fun Flow<CallState>.newRingsWithSound(): Flow<Boolean> = map { it.ringsWithSound }.distinctUntilChanged().drop(1).filter { it }

/** A ring takes the window unless a call is on in it or the join it was [asked] for still waits for the person: its sheets are in front then, and the ring stays a notification. */
internal fun ringTakesWindow(state: GroupCallState, asked: GroupCallJoin?): Boolean = !state.isEngaged && (asked == null || state.callId == asked.callId)
