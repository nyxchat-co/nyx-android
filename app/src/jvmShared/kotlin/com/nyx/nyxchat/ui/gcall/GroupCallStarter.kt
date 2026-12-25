package com.nyx.nyxchat.ui.gcall

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.ui.call.CallIpSheet
import com.nyx.nyxchat.ui.call.callPermissionNotice
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.platform.AppPermission
import com.nyx.nyxchat.ui.platform.rememberPermissionRequest
import com.nyx.nyxchat.ui.platform.showGroupCall
import com.nyx.nyxchat.utils.rememberPlatformContext
import kotlinx.coroutines.launch

/**
 * Asks for the call permissions, then starts a group call and opens its window. A call that shows the phone's IP address (a
 * mailbox chat, or a device that uses Tor) first asks about it, and a call that is not placed says why.
 * A start the mediator refuses for want of a subscription opens the paywall from the call window.
 */
@Composable
fun rememberGroupCallStarter(viewModel: ChatGroupCallViewModel): (groupId: String, video: Boolean, entry: GroupCallEntry) -> Unit {
    val context = rememberPlatformContext()
    val notifier = LocalInAppNotifier.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Triple<String, Boolean, Boolean>?>(null) }
    var warned by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val askPermissions = rememberPermissionRequest { outcome ->
        val (groupId, video, confirmed) = pending ?: return@rememberPermissionRequest
        pending = null
        if (outcome.granted[AppPermission.Microphone] == false) {
            notifier.show(callPermissionNotice(R.string.call_permission_microphone, outcome.canAskAgain, context))
            return@rememberPermissionRequest
        }
        // A refused camera joins with audio only; the camera control asks again in the call
        val cameraRefused = video && outcome.granted[AppPermission.Camera] == false
        if (cameraRefused) notifier.show(callPermissionNotice(R.string.call_permission_camera, outcome.canAskAgain, context))
        viewModel.start(groupId, video && !cameraRefused, confirmed) { why ->
            when (why) {
                null -> showGroupCall(context)
                // Tor came on since the person was asked
                GroupCallFailure.NOT_CONFIRMED -> warned = groupId to video
                else -> notifier.show(groupCallFailureText(why), NoticeTone.Info)
            }
        }
    }
    val requestPermissions = { groupId: String, video: Boolean, confirmed: Boolean ->
        pending = Triple(groupId, video, confirmed)
        askPermissions(
            buildList {
                add(AppPermission.Microphone)
                if (video) add(AppPermission.Camera)
                add(AppPermission.Notifications)
            },
        )
    }
    warned?.let { (groupId, video) ->
        CallIpSheet(
            confirmLabel = stringResource(R.string.call_ip_anyway),
            onConfirm = {
                warned = null
                requestPermissions(groupId, video, true)
            },
            onDismiss = { warned = null },
        )
    }
    return { groupId, video, entry ->
        when {
            viewModel.isBusy() -> notifier.show(R.string.gcall_error_busy, NoticeTone.Info)
            else -> scope.launch {
                if (!viewModel.worksHere()) {
                    notifier.show(R.string.gcall_main_device_only, NoticeTone.Info)
                    return@launch
                }
                // The chat's own DID decides, whatever the screen that asked believed
                if (entry == GroupCallEntry.WARNED || viewModel.needsWarning(groupId)) warned = groupId to video else requestPermissions(groupId, video, false)
            }
        }
    }
}
