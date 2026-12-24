package com.nyx.nyxchat.ui.settings.family

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.pay.FamilySlots
import com.nyx.nyxchat.domain.pay.SlotsResult
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.ScreenTitle
import com.nyx.nyxchat.ui.components.ScrollTitleBar
import com.nyx.nyxchat.ui.components.rememberGone
import com.nyx.nyxchat.ui.components.rememberTitleFade
import com.nyx.nyxchat.ui.components.sensitiveClipEntry
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FamilyUiState(
    val codes: List<String> = emptyList(),
    val busy: Boolean = false,
    val error: Int? = null,
    val removing: String? = null,
    val removingCancelsOthers: Boolean = false,
    val rejected: Boolean = false,
    val resetting: Boolean = false,
    val adding: Boolean = false,
)

@HiltViewModel
class FamilySlotsViewModel @Inject constructor(private val slots: FamilySlots) : ViewModel() {
    private val _state = MutableStateFlow(FamilyUiState())
    val state: StateFlow<FamilyUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val codes = unlessLocked(emptyList()) { slots.list() }
            _state.update { it.copy(codes = codes) }
        }
    }

    fun add() = run { slots.add() }

    fun dismissAdd() = _state.update { it.copy(adding = false) }

    fun confirmAdd() {
        dismissAdd()
        run { slots.add(confirmed = true) }
    }

    fun askRemove(code: String) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val knowsAll = unlessLocked(false) { slots.knowsAll() }
            _state.update { it.copy(busy = false, removing = code, removingCancelsOthers = !knowsAll) }
        }
    }

    fun dismissRemove() = _state.update { it.copy(removing = null) }

    fun confirmRemove() {
        val code = _state.value.removing ?: return
        dismissRemove()
        run { slots.remove(code) }
    }

    fun askReset(asking: Boolean) = _state.update { it.copy(resetting = asking) }

    fun confirmReset() {
        askReset(false)
        run { slots.reset() }
    }

    private fun run(action: suspend () -> SlotsResult) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val result = unlessLocked(SlotsResult.Failed) { action() }
            _state.update {
                when (result) {
                    is SlotsResult.Done -> it.copy(busy = false, codes = result.codes, rejected = false)
                    SlotsResult.Rejected -> it.copy(busy = false, rejected = true)
                    SlotsResult.Unconfirmed -> it.copy(busy = false, adding = true)
                    SlotsResult.Full -> it.copy(busy = false, error = R.string.family_full)
                    SlotsResult.NoFamilyPurchase -> it.copy(busy = false, error = R.string.family_no_purchase)
                    SlotsResult.Failed -> it.copy(busy = false, error = R.string.family_failed)
                }
            }
        }
    }
}

/** Settings, Subscription, Family codes: the payer of a family plan makes up to four codes and hands each to a member, who redeems it. */
@Composable
fun FamilySlotsScreen(navigationHandler: NavigationHandler, modifier: Modifier = Modifier, viewModel: FamilySlotsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.family_title)
    val scroll = rememberScrollState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(scroll)
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScrollTitleBar(title, titleGone, navigationHandler::navigateUp) },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).verticalScroll(scroll)) {
            ScreenTitle(
                title = title,
                fade = fade,
                hasBack = true,
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
            )
            Column(
                modifier = Modifier.padding(horizontal = Dimensions.contentPaddingHorizontal),
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            ) {
                Text(text = stringResource(R.string.family_intro, FamilySlots.MAX_SLOTS), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
                state.error?.let { Text(text = stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (state.rejected) {
                    Text(text = stringResource(R.string.family_rejected), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    GlassButton(text = stringResource(R.string.family_reset), onClick = { viewModel.askReset(true) }, size = ButtonSize.Large, fillMaxWidth = true, enabled = !state.busy, icon = null)
                }
                if (state.codes.isNotEmpty()) {
                    SettingsSection(title = stringResource(R.string.family_codes_section)) {
                        state.codes.forEachIndexed { index, code ->
                            if (index > 0) SettingsSectionDivider()
                            SettingsRow(
                                label = code,
                                onClick = { scope.launch { clipboard.setClipEntry(sensitiveClipEntry(code)) } },
                                onClickLabel = stringResource(R.string.family_copy),
                                showChevron = false,
                                trailing = { FlatButton(text = stringResource(R.string.family_remove), onClick = { viewModel.askRemove(code) }, size = ButtonSize.Small) },
                            )
                        }
                    }
                }
                if (state.codes.size < FamilySlots.MAX_SLOTS) {
                    GlassButton(text = stringResource(R.string.family_add), onClick = viewModel::add, size = ButtonSize.Large, fillMaxWidth = true, enabled = !state.busy, icon = null)
                }
            }
        }
    }
    if (state.adding) {
        BottomSheetModal(title = stringResource(R.string.family_add_title), onDismiss = viewModel::dismissAdd) {
            Text(text = stringResource(R.string.family_add_body), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            GlassButton(text = stringResource(R.string.family_add_confirm), onClick = viewModel::confirmAdd, size = ButtonSize.Medium, fillMaxWidth = true, icon = null)
            FlatButton(text = stringResource(R.string.family_cancel), onClick = viewModel::dismissAdd, size = ButtonSize.Medium, fillMaxWidth = true)
        }
    }
    if (state.resetting) {
        BottomSheetModal(title = stringResource(R.string.family_reset), onDismiss = { viewModel.askReset(false) }) {
            Text(text = stringResource(R.string.family_reset_confirm), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            GlassButton(text = stringResource(R.string.family_reset), onClick = viewModel::confirmReset, size = ButtonSize.Medium, fillMaxWidth = true, icon = null)
            FlatButton(text = stringResource(R.string.family_cancel), onClick = { viewModel.askReset(false) }, size = ButtonSize.Medium, fillMaxWidth = true)
        }
    }
    state.removing?.let {
        BottomSheetModal(title = stringResource(R.string.family_remove_title), onDismiss = viewModel::dismissRemove) {
            Text(text = stringResource(if (state.removingCancelsOthers) R.string.family_remove_body_others else R.string.family_remove_body), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            GlassButton(text = stringResource(R.string.family_remove), onClick = viewModel::confirmRemove, size = ButtonSize.Medium, fillMaxWidth = true, icon = null)
            FlatButton(text = stringResource(R.string.family_cancel), onClick = viewModel::dismissRemove, size = ButtonSize.Medium, fillMaxWidth = true)
        }
    }
}
