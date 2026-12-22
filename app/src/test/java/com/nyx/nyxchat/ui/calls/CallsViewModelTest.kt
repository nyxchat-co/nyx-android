package com.nyx.nyxchat.ui.calls

import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.usecase.DeleteCallsUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveCallLogUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class CallsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val log = MutableStateFlow(listOf(row("a"), row("b"), row("c")))
    private val repository: CallLogRepository = mock<CallLogRepository>().also { whenever(it.observeAll()).thenReturn(log) }
    private val viewModel by lazy { CallsViewModel(ObserveCallLogUseCase(repository), DeleteCallsUseCase(repository)) }

    private fun row(id: String) = CallLogRow(id, "c", "Ana", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 1L, null, canCall = true)

    @Test
    fun `should delete exactly the selected calls on confirm and leave selection`() = runTest {
        backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onToggle("a")
        viewModel.onToggle("c")
        viewModel.onDeleteSelectedClicked()

        viewModel.onDialogConfirmed()

        verify(repository).delete(listOf("a", "c"))
        assertFalse(viewModel.uiState.value.selection.isSelecting)
        assertNull(viewModel.uiState.value.dialog)
    }

    @Test
    fun `should close the delete dialog when the selection empties under it`() = runTest {
        backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.onToggle("a")
        viewModel.onDeleteSelectedClicked()

        log.value = listOf(row("b"), row("c"))

        assertNull(viewModel.uiState.value.dialog)
        assertEquals(emptySet<String>(), viewModel.uiState.value.selection.ids)
    }
}
