package com.nyx.nyxchat.ui.duress

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.security.usecase.DuressPinDroppedUseCase
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Says that the duress PIN is off and a new one is set in Settings. */
@Composable
fun DuressPinOffSheet(onDone: () -> Unit, onDismiss: () -> Unit) {
    BottomSheetModal(title = "", onDismiss = onDismiss) {
        Text(
            text = stringResource(R.string.change_pin_duress_cleared),
            color = NyxTheme.colors.content,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        GlassButton(
            text = stringResource(R.string.backup_action_done),
            onClick = onDone,
            modifier = Modifier.align(Alignment.End),
            icon = null,
            size = ButtonSize.Medium,
        )
    }
}

@HiltViewModel
class DuressPinDroppedViewModel @Inject constructor(
    private val dropped: DuressPinDroppedUseCase,
    auth: AuthenticationStateManager,
    calls: CallController,
) : ViewModel() {
    private val closed = MutableStateFlow(false)

    /** Never over the app lock or a ringing call. */
    val visible: Flow<Boolean> = combine(auth.isLocked, auth.isAuthenticated, calls.state.map { it.ringsHere }) { locked, authenticated, ringing ->
        !locked && authenticated && !ringing
    }
        .distinctUntilChanged()
        .map { free -> free && dropped.isDue() }
        .combine(closed) { due, closed -> due && !closed }

    fun confirm() {
        closed.value = true
        viewModelScope.launch {
            try {
                dropped.confirm()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not on the disk: the next unlock says it again
                Logger.taggedLogger<DuressPinDroppedViewModel>().d("Vault notice not stored: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Closed without a confirmation: the next unlock says it again. */
    fun dismiss() {
        closed.value = true
    }
}

/** Tells, over Home, that the vault's move to another key turned the duress PIN off. */
@Composable
fun DuressPinDroppedSheet(viewModel: DuressPinDroppedViewModel = hiltViewModel()) {
    val visible by viewModel.visible.collectAsStateWithLifecycle(initialValue = false)
    if (visible) DuressPinOffSheet(onDone = viewModel::confirm, onDismiss = viewModel::dismiss)
}
