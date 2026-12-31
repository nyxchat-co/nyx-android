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
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase
import com.nyx.nyxchat.domain.devices.LeftNotice
import com.nyx.nyxchat.ui.backup.ErrorLine
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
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

/** Where a linked device is with the history it asks its main device for over the LAN. */
enum class HistoryStep { IDLE, RUNNING, DONE, NOT_ON_NETWORK, MAIN_AWAY, FAILED }

@HiltViewModel
class LinkedHistoryViewModel @Inject constructor(
    private val fetchHistory: FetchHistoryUseCase,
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

    private val _step = MutableStateFlow(HistoryStep.IDLE)
    val step: StateFlow<HistoryStep> = _step.asStateFlow()

    /** A linked device asks for the history its snapshot left out; the main device must be on the same network. */
    fun onHistoryClicked() {
        if (_step.value == HistoryStep.RUNNING) return
        _step.value = HistoryStep.RUNNING
        launchWithErrorHandling(onError = { _step.value = HistoryStep.FAILED }) {
            _step.value = when (fetchHistory()) {
                FetchHistoryUseCase.Outcome.Done -> HistoryStep.DONE
                FetchHistoryUseCase.Outcome.NoMainDevice, FetchHistoryUseCase.Outcome.Failed -> HistoryStep.FAILED
                FetchHistoryUseCase.Outcome.MainAway -> HistoryStep.MAIN_AWAY
                FetchHistoryUseCase.Outcome.NotOnNetwork -> HistoryStep.NOT_ON_NETWORK
            }
        }
    }
}

/** What a linked device shows under Linked devices: the note on its history and the button that fetches it from the main device. */
@Composable
fun LinkedHistorySection(viewModel: LinkedHistoryViewModel = hiltViewModel()) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val leaving by viewModel.leaving.collectAsStateWithLifecycle()
    PinStepUpHost(viewModel.stepUp)
    val secondary = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA)
    Text(text = stringResource(R.string.linked_devices_history_note), style = MaterialTheme.typography.bodyMedium, color = secondary)
    when (step) {
        HistoryStep.DONE -> Text(text = stringResource(R.string.linked_devices_history_done), style = MaterialTheme.typography.bodyMedium)
        HistoryStep.RUNNING -> Text(text = stringResource(R.string.linked_devices_history_running), style = MaterialTheme.typography.bodyMedium)
        else -> {
            Text(text = stringResource(R.string.linked_devices_history_hint), style = MaterialTheme.typography.bodyMedium, color = secondary)
            val failure = when (step) {
                HistoryStep.NOT_ON_NETWORK -> R.string.linked_devices_history_not_on_network
                HistoryStep.MAIN_AWAY -> R.string.linked_devices_history_main_away
                HistoryStep.FAILED -> R.string.linked_devices_history_failed
                else -> null
            }
            failure?.let { ErrorLine(stringResource(it)) }
            GlassButton(
                text = stringResource(R.string.linked_devices_history_action),
                onClick = viewModel::onHistoryClicked,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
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
