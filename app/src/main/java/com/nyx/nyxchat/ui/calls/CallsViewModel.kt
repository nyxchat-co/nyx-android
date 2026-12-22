package com.nyx.nyxchat.ui.calls

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.usecase.DeleteCallsUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveCallLogUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

enum class CallsDialog { DELETE_SELECTED, CLEAR_LOG }

@HiltViewModel
class CallsViewModel @Inject constructor(
    observeCallLog: ObserveCallLogUseCase,
    private val deleteCalls: DeleteCallsUseCase,
) : BaseViewModel() {
    private val selection = MutableStateFlow(CallSelection())
    private val dialog = MutableStateFlow<CallsDialog?>(null)

    val uiState: StateFlow<CallsUiState> = combine(
        observeCallLog().onEach { list ->
            selection.update { it.keeping(list.mapTo(HashSet()) { row -> row.callId }) }
            if (!selection.value.isSelecting && dialog.value == CallsDialog.DELETE_SELECTED) dialog.value = null
        },
        selection,
        dialog,
    ) { list, picked, asking -> CallsUiState(rows = list, isLoaded = true, selection = picked, dialog = asking) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallsUiState())

    fun onToggle(callId: String) = selection.update { it.toggle(callId) }

    fun onExitSelection() = selection.update { CallSelection() }

    fun onDeleteSelectedClicked() = dialog.update { CallsDialog.DELETE_SELECTED }

    fun onClearLogClicked() = dialog.update { CallsDialog.CLEAR_LOG }

    fun onDialogDismissed() = dialog.update { null }

    fun onDialogConfirmed() {
        val asked = dialog.value ?: return
        val picked = selection.value.ids.toList()
        dialog.update { null }
        selection.update { CallSelection() }
        launchWithErrorHandling {
            when (asked) {
                CallsDialog.DELETE_SELECTED -> deleteCalls(picked)
                CallsDialog.CLEAR_LOG -> deleteCalls.all()
            }
        }
    }
}

data class CallsUiState(
    val rows: List<CallLogRow> = emptyList(),
    val isLoaded: Boolean = false,
    val selection: CallSelection = CallSelection(),
    val dialog: CallsDialog? = null,
)
