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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.AutoLaunchPrompt
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.settings.openPhoneSettings
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject

@HiltViewModel
class AutoLaunchViewModel @Inject constructor(
    val offer: AutoLaunchPrompt,
    lockScreen: LockScreenCallsPrompt,
    auth: AuthenticationStateManager,
    calls: CallController,
) : ViewModel() {
    /** Never over the app lock, a ringing call, or the lock-screen sheet, which has the visit when both are due. */
    val visible: Flow<Boolean> = combine(
        offer.visible,
        combine(lockScreen.visible, lockScreen.shownInProcess) { due, shown -> due || shown },
        auth.isLocked,
        auth.isAuthenticated,
        calls.state.map { it.ringsHere },
    ) { offered, lockScreenHasTheVisit, locked, authenticated, ringing ->
        offered && !lockScreenHasTheVisit && !locked && authenticated && !ringing
    }.distinctUntilChanged()
}

/** Asks once to turn on "Auto launch", so a ColorOS phone starts Nyx for a call after the app was swiped away. */
@Composable
fun AutoLaunchSheet(viewModel: AutoLaunchViewModel = hiltViewModel()) {
    val offer = viewModel.offer
    val visible by viewModel.visible.collectAsStateWithLifecycle(initialValue = false)
    if (!visible) return
    LaunchedEffect(Unit) { offer.shown() }
    val context: Context = LocalContext.current
    BottomSheetModal(title = stringResource(R.string.auto_launch_title), onDismiss = offer::dismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Text(
                text = stringResource(R.string.auto_launch_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            )
            GlassButton(
                text = stringResource(R.string.lock_screen_calls_open),
                onClick = {
                    offer.dismiss()
                    context.openPhoneSettings()
                },
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.lock_screen_calls_not_now),
                onClick = offer::dismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}
