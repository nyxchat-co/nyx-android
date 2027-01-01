package com.nyx.nyxchat.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    private val relink: RelinkAtMaximum,
    level: ObservePrivacyLevelUseCase,
) : BaseViewModel() {

    /** This device was linked below Maximum and is at it: it says so until it is linked again. */
    val linkedBelowMaximum: StateFlow<Boolean> = level().map { relink.atMaximum().thisDevice }
        // A lock that closed the database: the next collection asks again
        .catch { Logger.w(TAG, "The pair to the main device was not read (${it.javaClass.simpleName})") }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)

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

    private companion object {
        const val TAG = "UnlinkDeviceViewModel"
    }
}

/** What a linked device can do under Linked devices: leave the account. */
@Composable
fun UnlinkDeviceSection(viewModel: UnlinkDeviceViewModel = hiltViewModel()) {
    val leaving by viewModel.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(viewModel.stepUp)
    val linkedBelowMaximum by viewModel.linkedBelowMaximum.collectAsStateWithLifecycle()
    if (linkedBelowMaximum) {
        Text(
            text = stringResource(R.string.max_anonymity_relink_this),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
        )
    }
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
