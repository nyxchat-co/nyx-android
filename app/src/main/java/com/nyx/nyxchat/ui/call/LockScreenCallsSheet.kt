package com.nyx.nyxchat.ui.call

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.AutoLaunchPrompt
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.openNotificationSettings
import com.nyx.nyxchat.ui.settings.openOverlaySettings
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject

@HiltViewModel
class LockScreenCallsViewModel @Inject constructor(
    val offer: LockScreenCallsPrompt,
    autoLaunch: AutoLaunchPrompt,
    auth: AuthenticationStateManager,
    calls: CallController,
    groupRinger: GroupCallRinger,
) : ViewModel() {
    /**
     * The sheet never shows over the app lock or the PIN, nor while a call rings here, nor, unless a ring was hidden, after the auto-launch
     * sheet in this visit, and is not counted as shown then.
     */
    val visible: Flow<Boolean> = combine(
        offer.visible,
        combine(autoLaunch.shownInProcess, offer.ringHidden) { shown, ringHidden -> shown && !ringHidden },
        auth.isLocked,
        auth.isAuthenticated,
        combine(calls.state, groupRinger.ringing) { call, groups -> call.ringsHere || groups.isNotEmpty() },
    ) { offered, autoLaunchHasTheVisit, locked, authenticated, ringing ->
        offered && !autoLaunchHasTheVisit && !locked && authenticated && !ringing
    }.distinctUntilChanged()
}

/** Asks once, after a first missed call, for Display over other apps, and once after a ring the lock screen hid for the notification switches. */
@Composable
fun LockScreenCallsSheet(viewModel: LockScreenCallsViewModel = hiltViewModel()) {
    val offer = viewModel.offer
    val visible by viewModel.visible.collectAsStateWithLifecycle(initialValue = false)
    LifecycleResumeEffect(offer) {
        offer.recheck()
        onPauseOrDispose { }
    }
    if (!visible) return
    val ringHidden by offer.ringHidden.collectAsStateWithLifecycle()
    LaunchedEffect(ringHidden) { offer.shown() }
    val context: Context = LocalContext.current
    LockScreenCallsSheetContent(
        ringHidden = ringHidden,
        onOpen = {
            offer.dismiss()
            if (ringHidden) context.openNotificationSettings() else context.openOverlaySettings()
        },
        onDismiss = offer::dismiss,
    )
}

@Composable
internal fun LockScreenCallsSheetContent(ringHidden: Boolean, onOpen: () -> Unit, onDismiss: () -> Unit) {
    BottomSheetModal(title = stringResource(if (ringHidden) R.string.lock_screen_calls_hidden_title else R.string.lock_screen_calls_title), onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Text(
                text = stringResource(if (ringHidden) R.string.lock_screen_calls_hidden_message else R.string.lock_screen_calls_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            )
            GlassButton(
                text = stringResource(R.string.lock_screen_calls_open),
                onClick = onOpen,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.lock_screen_calls_not_now),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}
