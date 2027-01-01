package com.nyx.nyxchat.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The one question to a main device that is at Maximum with devices linked below it ([RelinkAtMaximum]), however it got there:
 * an update, or a raise made on another device. A move made in Settings asks on its own sheet.
 */
@HiltViewModel
class RelinkViewModel @Inject constructor(
    private val relink: RelinkAtMaximum,
    devices: LinkedDevices,
    level: ObservePrivacyLevelUseCase,
    private val setPrivacyLevel: SetPrivacyLevelUseCase,
    auth: AuthenticationStateManager,
    calls: CallController,
    pinStepUp: PinStepUp,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    /** Asks for the PIN in front of unlinking, as removing a device does. */
    val stepUp: PinStepUpPrompt = pinStepUp.prompt(viewModelScope)

    /** What was answered here, which the stored answer follows. */
    private val answered = MutableStateFlow(emptySet<String>())

    /** The devices to ask about; empty for no question. Never over the app lock or a ringing call. */
    val asked: Flow<List<OwnDevice>> = combine(
        // A change under way is not asked over: the move it belongs to may have the answer already
        combine(devices.observe(), level(), setPrivacyLevel.switching) { _, _, switching -> switching }
            .map { switching -> if (switching) emptyList() else relink.unasked() },
        answered,
        auth.isLocked,
        auth.isAuthenticated,
        calls.state.map { it.ringsHere },
    ) { devicesToAsk, done, locked, authenticated, ringing ->
        if (locked || !authenticated || ringing) emptyList() else devicesToAsk.filterNot { it.id in done }
    }
        // A lock that closed the database: the next collection asks again
        .catch { Logger.w(TAG, "The linked devices were not read (${it.javaClass.simpleName})") }
        .distinctUntilChanged()

    /** Closed without the PIN, the question stays open. */
    fun onUnlink(devices: List<OwnDevice>) = stepUp.require { answer(devices) { setPrivacyLevel.unlinkAtMaximum(it) } }

    /** "Not now", and the sheet swiped away. */
    fun onKeep(devices: List<OwnDevice>) = answer(devices) { relink.keep(it) }

    private fun answer(devices: List<OwnDevice>, act: suspend (List<String>) -> Unit) {
        val ids = devices.map { it.id }
        answered.update { it + ids }
        // Confirmed by the person: leaving the screen does not cut it short
        appScope.launch {
            try {
                act(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The answer was not carried out (${e.javaClass.simpleName})")
            }
        }
    }

    private companion object {
        const val TAG = "RelinkViewModel"
    }
}

@Composable
fun RelinkSheet(viewModel: RelinkViewModel = hiltViewModel()) {
    val devices by viewModel.asked.collectAsStateWithLifecycle(initialValue = emptyList())
    // Gone with the sheet while the app is locked or a call rings: a dialog would be drawn over both
    if (devices.isEmpty()) return
    PinStepUpHost(viewModel.stepUp)
    BottomSheetModal(title = stringResource(R.string.max_anonymity_title), onDismiss = { viewModel.onKeep(devices) }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Text(
                text = stringResource(R.string.max_anonymity_relink_devices, devices.joinToString { it.name }),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
            Text(
                text = stringResource(R.string.max_anonymity_relink_keep),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
            )
            GlassButton(
                text = stringResource(R.string.main_replaced_unlink_action),
                onClick = { viewModel.onUnlink(devices) },
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.lock_screen_calls_not_now),
                onClick = { viewModel.onKeep(devices) },
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}
