package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.hasPermission
import com.nyx.nyxchat.ui.platform.openAppSettings
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.utils.rememberPlatformContext

/** What the composer's microphone needs from the screen: the permission flow and the whistle warning. */
internal class ChatMicrophone(
    val refusal: MicrophoneRefusal?,
    val onPress: () -> Unit,
    val onAllow: () -> Unit,
    val warningVisible: Boolean,
    val onWriteInstead: () -> Unit,
    val onRecordAnyway: () -> Unit,
    val focusRequest: Int,
)

/**
 * RECORD_AUDIO is asked the way the in-app camera asks for CAMERA: checked when the mic is pressed,
 * requested at once when missing. A refusal shows why it is needed under the composer, with a way
 * to ask again; one Android will not ask about again points at Nyx's settings instead, and a grant
 * made there clears the reason when the chat comes back. A grant starts nothing, since the press
 * the dialog interrupted is over: the next hold records.
 *
 * There is no microphone foreground service for voice notes, so a recording stops when the chat
 * leaves the foreground, and its note is kept.
 */
@Composable
internal fun rememberChatMicrophone(viewModel: ChatViewModel, isWhistle: Boolean): ChatMicrophone {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refusal by remember { mutableStateOf<MicrophoneRefusal?>(null) }
    var focusRequest by remember { mutableIntStateOf(0) }
    val requestPermission = rememberPermissionRequest { outcome ->
        refusal = microphoneRefusalOf(outcome.granted[AppPermission.Microphone] == true, outcome.canAskAgain)
    }
    val warningViewModel: WhistleVoiceWarningViewModel = hiltViewModel()
    val warningVisible by warningViewModel.visible.collectAsStateWithLifecycle()

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> viewModel.onScreenStopped()
                Lifecycle.Event.ON_START -> {
                    viewModel.onScreenStarted()
                    if (hasPermission(context, AppPermission.Microphone)) {
                        refusal = null
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    return ChatMicrophone(
        refusal = refusal,
        // The first press in a whistle shows the warning instead, and the next hold records
        onPress = {
            if (warningViewModel.onMicPressed(isWhistle)) {
                if (hasPermission(context, AppPermission.Microphone)) {
                    refusal = null
                    viewModel.onVoiceRecordPressed()
                } else {
                    requestPermission(listOf(AppPermission.Microphone))
                }
            }
        },
        onAllow = {
            if (refusal == MicrophoneRefusal.OPEN_SETTINGS) {
                if (!openAppSettings(context)) {
                    notifier.show(R.string.error_unable_to_open_settings, NoticeTone.Error)
                }
            } else {
                requestPermission(listOf(AppPermission.Microphone))
            }
        },
        warningVisible = warningVisible,
        onWriteInstead = {
            warningViewModel.onDismissed()
            focusRequest++
        },
        onRecordAnyway = warningViewModel::onDismissed,
        focusRequest = focusRequest,
    )
}
