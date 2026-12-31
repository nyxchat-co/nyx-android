package com.nyx.nyxchat.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.theme.ButtonSize
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Where a linked device is with leaving its account by itself. */
enum class LeaveStep { IDLE, CONFIRMING, LEAVING }

@HiltViewModel
class UnlinkDeviceViewModel @Inject constructor(
    private val leaver: dagger.Lazy<DeviceLeaver>,
    private val left: LeftNotice,
    pinStepUp: PinStepUp,
    @ApplicationScope private val appScope: CoroutineScope,
) : BaseViewModel() {

    val stepUp = pinStepUp.prompt(viewModelScope)

    private val _leaving = MutableStateFlow(LeaveStep.IDLE)
    val leaving: StateFlow<LeaveStep> = _leaving.asStateFlow()

    /** Behind the PIN, then a question; the device only leaves once it is answered. */
    fun onUnlinkClicked() {
        if (_leaving.value == LeaveStep.IDLE) stepUp.require { _leaving.value = LeaveStep.CONFIRMING }
    }

    fun onUnlinkDismissed() {
        if (_leaving.value == LeaveStep.CONFIRMING) _leaving.value = LeaveStep.IDLE
    }

    /** The device closes its own accounts and wipes; the app restarts itself once it is done. */
    fun onUnlinkConfirmed() {
        if (_leaving.value != LeaveStep.CONFIRMING) return
        _leaving.value = LeaveStep.LEAVING
        // Not this screen's: once the others are told, the erase follows even if it is left
        appScope.launch {
            try {
                left.send()
                leaver.get().leave(notice = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _leaving.value = LeaveStep.IDLE
                handleError(e)
            }
        }
    }
}

/** What a linked device can do under Linked devices: leave the account. */
@Composable
fun UnlinkDeviceSection(viewModel: UnlinkDeviceViewModel = hiltViewModel()) {
    val leaving by viewModel.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(viewModel.stepUp)
    GlassButton(
        text = stringResource(R.string.main_replaced_unlink),
        onClick = viewModel::onUnlinkClicked,
        enabled = leaving == LeaveStep.IDLE,
        fillMaxWidth = true,
        size = ButtonSize.Medium,
    )
    InfoModal(
        isVisible = leaving == LeaveStep.CONFIRMING,
        title = stringResource(R.string.main_replaced_unlink_title),
        message = stringResource(R.string.main_replaced_unlink_message),
        primaryButtonText = stringResource(R.string.main_replaced_unlink_action),
        secondaryButtonText = stringResource(R.string.backup_action_cancel),
        onPrimaryClick = viewModel::onUnlinkConfirmed,
        onSecondaryClick = viewModel::onUnlinkDismissed,
        onDismiss = viewModel::onUnlinkDismissed,
        isError = true,
    )
}
