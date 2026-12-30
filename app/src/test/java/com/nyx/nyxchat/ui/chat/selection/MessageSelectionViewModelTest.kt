package com.nyx.nyxchat.ui.chat.selection

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.usecase.DeleteMessagesUseCase
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The message selection of one chat: what starts it, what ends it, and that delete acts on the ids and ends it. */
@OptIn(ExperimentalCoroutinesApi::class)
class MessageSelectionViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val delete: DeleteMessagesUseCase = mock()
    private val viewModel = MessageSelectionViewModel(delete, SavedStateHandle(mapOf("conversationId" to "chat-1")))

    private fun select(vararg ids: String) = ids.forEach(viewModel::start)

    @Test
    fun `should start selecting with the long-pressed message`() {
        viewModel.start("a")

        assertTrue(viewModel.state.value.isSelecting)
        assertEquals(listOf("a"), viewModel.state.value.selectedIds.toList())
    }

    @Test
    fun `should add and remove messages on tap, and end when the last one goes`() {
        viewModel.start("a")
        viewModel.toggle("b")
        viewModel.toggle("a")
        assertEquals(listOf("b"), viewModel.state.value.selectedIds.toList())

        viewModel.askDelete()
        viewModel.toggle("b")

        assertFalse(viewModel.state.value.isSelecting)
        assertFalse("the sheet closes with the selection", viewModel.state.value.confirmingDelete)
    }

    @Test
    fun `should leave selection and close what it opened on clear`() {
        viewModel.start("a")
        viewModel.openForward()
        viewModel.askDelete()

        viewModel.clear()

        assertEquals(MessageSelectionState(), viewModel.state.value)
    }

    @Test
    fun `should open a sheet for the message of a menu without selection mode, and let it go with the sheet`() {
        listOf<Pair<() -> Unit, () -> Unit>>(
            { viewModel.askDelete(fromMenu = "a") } to viewModel::dismissDelete,
            { viewModel.openForward(fromMenu = "a") } to viewModel::closeForward,
        ).forEach { (open, dismiss) ->
            open()
            assertEquals(listOf("a"), viewModel.state.value.selectedIds.toList())
            assertFalse(viewModel.state.value.isSelecting)

            dismiss()

            assertEquals(MessageSelectionState(), viewModel.state.value)
        }
    }

    @Test
    fun `should open the sheets only while something is selected`() {
        viewModel.askDelete()
        viewModel.openForward()

        assertEquals(MessageSelectionState(), viewModel.state.value)
    }

    @Test
    fun `should drop selected messages that are no longer in the list`() {
        select("a", "b")

        viewModel.retain(setOf("b", "c"))

        assertEquals(listOf("b"), viewModel.state.value.selectedIds.toList())
        viewModel.retain(emptySet())
        assertFalse(viewModel.state.value.isSelecting)
    }

    @Test
    fun `should keep the state as it was when everything selected is still there`() {
        select("a", "b")
        val before = viewModel.state.value

        viewModel.retain(setOf("a", "b", "c"))

        assertEquals(before, viewModel.state.value)
    }

    @Test
    fun `should delete for me the selected ids of the chat and end selection`() = runTest {
        whenever(delete.forMe(any(), any())).thenReturn(DeleteForMeResult(removed = 2, kept = 0))
        select("a", "b")

        viewModel.deleteForMe()
        main.testDispatcher.scheduler.advanceUntilIdle()

        verify(delete).forMe("chat-1", listOf("a", "b"))
        assertFalse(viewModel.state.value.isSelecting)
    }

    @Test
    fun `should say so when a message stays after delete for me`() = runTest {
        whenever(delete.forMe(any(), any())).thenReturn(DeleteForMeResult(removed = 1, kept = 1))
        select("a", "b")
        val notices = mutableListOf<Int>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { notices += it } }

        viewModel.deleteForMe()
        main.testDispatcher.scheduler.advanceUntilIdle()
        job.cancel()

        assertEquals(listOf(R.string.message_delete_kept), notices)
        assertFalse(viewModel.state.value.isSelecting)
    }

    @Test
    fun `should delete for everyone and stay quiet when it went`() = runTest {
        whenever(delete.forEveryone(any(), any())).thenReturn(2)
        select("a", "b")
        val notices = mutableListOf<Int>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { notices += it } }

        viewModel.deleteForEveryone()
        main.testDispatcher.scheduler.advanceUntilIdle()
        job.cancel()

        verify(delete).forEveryone("chat-1", listOf("a", "b"))
        assertFalse(viewModel.state.value.isSelecting)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `should say so when delete for everyone is refused`() = runTest {
        whenever(delete.forEveryone(any(), any())).thenReturn(0)
        select("a")
        val notices = mutableListOf<Int>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { notices += it } }

        viewModel.deleteForEveryone()
        main.testDispatcher.scheduler.advanceUntilIdle()
        job.cancel()

        assertEquals(listOf(R.string.message_delete_everyone_refused), notices)
    }

    @Test
    fun `should say so when delete for everyone fails`() = runTest {
        whenever(delete.forEveryone(any(), any())).thenThrow(IllegalStateException("db"))
        select("a")
        val notices = mutableListOf<Int>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { notices += it } }

        viewModel.deleteForEveryone()
        main.testDispatcher.scheduler.advanceUntilIdle()
        job.cancel()

        assertEquals(listOf(R.string.message_delete_everyone_refused), notices)
    }

    @Test
    fun `should do nothing when deleting with nothing selected`() = runTest {
        viewModel.deleteForMe()
        viewModel.deleteForEveryone()
        main.testDispatcher.scheduler.advanceUntilIdle()

        verify(delete, never()).forMe(any(), any())
        verify(delete, never()).forEveryone(any(), any())
    }

    @Test
    fun `should keep the ids out of its text`() {
        viewModel.start("secret-message-id")

        assertFalse(viewModel.state.value.toString().contains("secret-message-id"))
    }
}
