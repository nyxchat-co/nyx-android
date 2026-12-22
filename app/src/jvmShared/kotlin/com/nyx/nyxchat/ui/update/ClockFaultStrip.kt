package com.nyx.nyxchat.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.websocket.usecase.ObserveClockFaultUseCase
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Whether this device's clock looks wrong ([ObserveClockFaultUseCase]), for the banner. */
@HiltViewModel
class ClockFaultViewModel @Inject constructor(
    observeClockFaultUseCase: ObserveClockFaultUseCase,
) : ViewModel() {
    val clockFault: StateFlow<Boolean> = observeClockFaultUseCase()
}

/**
 * The quiet banner above the signed-in app while frames fail the time check, with a button that
 * calls [onOpenSettings] when the platform has a date and time screen to open. It clears by itself
 * once a frame passes. Compose it only past the PIN.
 */
@Composable
fun ClockFaultStrip(
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
    viewModel: ClockFaultViewModel = hiltViewModel(),
) {
    val clockFault by viewModel.clockFault.collectAsStateWithLifecycle()
    if (clockFault) ClockFaultBanner(onOpenSettings, modifier)
}

/** The banner itself: "The time looks wrong", with a button that calls [onOpenSettings] where there is a screen to open. */
@Composable
internal fun ClockFaultBanner(onOpenSettings: (() -> Unit)?, modifier: Modifier = Modifier) {
    WhistleBanner(
        message = stringResource(R.string.clock_fault_message),
        modifier = modifier,
        action = onOpenSettings?.let { open ->
            { WhistleBannerAction(label = stringResource(R.string.clock_fault_action), onClick = open) }
        },
    )
}
