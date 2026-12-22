package com.nyx.nyxchat.ui.call

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeAction
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.openAppSettings
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.ui.platform.showCall
import com.nyx.nyxchat.ui.settings.fullScreenIntentNotice
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.launch

/**
 * Asks for the call permissions, then places a call to a conversation and opens the call window.
 * A call that leaves Tor (a mailbox chat, or a device that uses Tor) first asks about the IP address, and a call
 * placed while another is on says why it was not.
 */
@Composable
fun rememberCallStarter(callViewModel: ChatCallViewModel): (conversationId: String, media: CallMedia, entry: ChatCallEntry) -> Unit {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Triple<String, CallMedia, Boolean>?>(null) }
    var warned by remember { mutableStateOf<Pair<String, CallMedia>?>(null) }
    val askPermissions = rememberPermissionRequest { outcome ->
        val (conversationId, media, confirmed) = pending ?: return@rememberPermissionRequest
        pending = null
        if (outcome.granted[AppPermission.Microphone] == false) {
            notifier.show(callPermissionNotice(R.string.call_permission_microphone, outcome.canAskAgain, context))
            return@rememberPermissionRequest
        }
        // A refused camera places the call with audio only, as answering one does
        val cameraRefused = media == CallMedia.VIDEO && outcome.granted[AppPermission.Camera] == false
        if (cameraRefused) notifier.show(callPermissionNotice(R.string.call_permission_camera, outcome.canAskAgain, context))
        // A call that cannot take the whole screen to ring still rings as a heads-up; this says how to fix it
        context.fullScreenIntentNotice()?.let(notifier::show)
        val placed = if (cameraRefused) CallMedia.AUDIO else media
        callViewModel.start(conversationId, placed, confirmed, onFailed = { notifier.show(R.string.call_error_unavailable, NoticeTone.Error) }) { showCall(context) }
    }
    val requestPermissions = { conversationId: String, media: CallMedia, confirmed: Boolean ->
        pending = Triple(conversationId, media, confirmed)
        askPermissions(
            buildList {
                add(AppPermission.Microphone)
                if (media == CallMedia.VIDEO) add(AppPermission.Camera)
                add(AppPermission.Notifications)
            },
        )
    }
    warned?.let { (conversationId, media) ->
        CallIpSheet(
            confirmLabel = stringResource(R.string.call_ip_anyway),
            onConfirm = {
                warned = null
                requestPermissions(conversationId, media, true)
            },
            onDismiss = { warned = null },
        )
    }
    return { conversationId, media, entry ->
        when {
            entry == ChatCallEntry.Hidden -> Unit
            callViewModel.isBusy() -> notifier.show(R.string.call_busy, NoticeTone.Info)
            else -> scope.launch {
                // Without the subscription the mediator asks for, the paywall opens in the place of the call
                if (callViewModel.paywallBlocks()) return@launch
                when {
                    entry == ChatCallEntry.Warned -> warned = conversationId to media
                    // The chat's own DID decides, whatever the screen that asked believed
                    callViewModel.needsWarning(conversationId) -> warned = conversationId to media
                    else -> requestPermissions(conversationId, media, false)
                }
            }
        }
    }
}

/** Why a call needs a permission the system refused; one it will not ask about again leads to the app's settings. */
internal fun callPermissionNotice(@StringRes text: Int, canAskAgain: Boolean, context: PlatformContext): NyxNotice = NyxNotice(
    NoticeTone.Error,
    NoticeText(text),
    action = if (canAskAgain) null else NoticeAction(R.string.call_screen_permission_open) { openAppSettings(context) },
)
