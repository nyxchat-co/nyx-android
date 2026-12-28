package com.nyx.nyxchat.ui.call

import android.app.KeyguardManager
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.ui.components.ModalHazeWindow
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NyxNotificationHost
import com.nyx.nyxchat.ui.notification.PendingChatRequestStore
import com.nyx.nyxchat.ui.security.LocalScreenSecurity
import com.nyx.nyxchat.ui.security.applyScreenSecurity
import com.nyx.nyxchat.ui.security.excludeFromAutofill
import com.nyx.nyxchat.ui.security.hideRecentsThumbnail
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.applyWindowTheme
import com.nyx.nyxchat.ui.theme.nyxColorsFor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The call's own window (`docs/protocols/calls.md`, "On the device"): over the lock screen, in its own task, out of the
 * recents and, while "Screen security" is on, `FLAG_SECURE`. A deliberate exception to the single-activity rule.
 * While the call is generic it shows no name; Answer leads to the app's PIN pad on this screen.
 * It is not exported, so only the app's own notification intents reach it.
 */
@AndroidEntryPoint
class CallActivity : ComponentActivity() {

    @Inject
    lateinit var observeScreenSecurity: ObserveScreenSecurityUseCase

    @Inject
    lateinit var chatRequests: PendingChatRequestStore

    private val viewModel: CallViewModel by viewModels()
    private val chatAfterCall: ChatAfterCall by viewModels()
    private val notifier = InAppNotifier()
    private var inPip by mutableStateOf(false)

    /** The phone was locked or its screen went off over this window, so the person did not leave it for another app. */
    private var stoppedByLock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        applyWindowTheme(nyxColorsFor(ThemeMode.DARK))
        window.applyScreenSecurity(observeScreenSecurity().value)
        window.excludeFromAutofill()
        hideRecentsThumbnail()
        lifecycleScope.launch { observeScreenSecurity().collect(window::applyScreenSecurity) }
        // Before the notification's Answer is sent, so that it sees the call answered
        lifecycleScope.launch { viewModel.state.collect(chatAfterCall::follow) }
        if (savedInstanceState == null) act(intent)
        dismissKeyguardForPin()
        // The ended screen of a call that needs a subscription asks for the paywall, so it stays until it is seen
        closeWhenEndedUnseen(viewModel.state.map { (it.phase == CallPhase.ENDED && it.ended?.failure != CallFailure.NEEDS_SUBSCRIPTION) || it.handOver != null }, ::close)
        onBackPressedDispatcher.addCallback(this) { close() }
        setContent {
            val screenSecurity by observeScreenSecurity().collectAsStateWithLifecycle()
            MyApplicationTheme(themeMode = ThemeMode.DARK) {
                CompositionLocalProvider(LocalScreenSecurity provides screenSecurity) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        ModalHazeWindow {
                            // Notices of its own: what the app says elsewhere has no place over a lock screen
                            CompositionLocalProvider(LocalInAppNotifier provides notifier) {
                                CallRoot(
                                    viewModel = viewModel,
                                    onClose = ::close,
                                    onPinAccepted = chatAfterCall::onPinAccepted,
                                    compact = inPip,
                                )
                            }
                            NyxNotificationHost(notifier, Modifier.align(Alignment.TopCenter).statusBarsPadding())
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        act(intent)
    }

    override fun onStart() {
        super.onStart()
        stoppedByLock = false
        viewModel.video.setScreenVisible(true)
        viewModel.onScreenVisible(true)
    }

    // Outgoing video pauses while the screen is not showing (`docs/protocols/calls.md`, "On the device"); a picture-in-picture window still shows it
    override fun onStop() {
        super.onStop()
        stoppedByLock = !inPip && (isPhoneLocked || getSystemService(PowerManager::class.java)?.isInteractive == false)
        viewModel.video.setScreenVisible(false)
        if (!isChangingConfigurations) viewModel.onScreenVisible(false)
        // The group call's window has covered this one
        if (viewModel.state.value.handOver != null) finishAndRemoveTask()
    }

    /** Home or recents during a video call shrinks it to a window; an audio call just goes on in its notification. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val call = viewModel.state.value
        val video = call.phase == CallPhase.ACTIVE && (call.call?.localMedia == CallMedia.VIDEO || call.call?.remoteMedia == CallMedia.VIDEO)
        if (video && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(9, 16)).build())
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // The service holds no camera type, so the local camera stops in the small window
        viewModel.video.setPictureInPicture(isInPictureInPictureMode)
    }

    private val isPhoneLocked: Boolean get() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun close() {
        if (isFinishing) return
        // Behind the phone's lock the chat waits for the unlock: only this window shows over it
        val inFront = stoppedByLock || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        chatAfterCall.chat(viewModel.state.value, inFront)?.let { openChatAfterCall(it, chatRequests) }
        finishAndRemoveTask()
    }

    /** The notification's action, taken once when it arrives. A plain open changes nothing. */
    private fun act(intent: Intent?) {
        when (intent?.action) {
            ACTION_ANSWER -> viewModel.send(CallEvent.AnswerTapped)
            ACTION_HANG_UP -> viewModel.send(CallEvent.HangUp)
            else -> Unit
        }
    }

    /** Answer on a generic ring puts the PIN pad up; the device keyguard is asked to go as the pad shows. */
    private fun dismissKeyguardForPin() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.map { it.showsPinPad }.distinctUntilChanged().collect { shows ->
                    val keyguard = getSystemService(KeyguardManager::class.java)
                    if (shows && keyguard?.isKeyguardLocked == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        keyguard.requestDismissKeyguard(this@CallActivity, null)
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_SHOW = "com.nyx.nyxchat.call.SHOW"
        const val ACTION_ANSWER = "com.nyx.nyxchat.call.ANSWER"
        const val ACTION_HANG_UP = "com.nyx.nyxchat.call.HANG_UP"

        fun intent(context: Context): Intent = Intent(context, CallActivity::class.java).setAction(ACTION_SHOW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
