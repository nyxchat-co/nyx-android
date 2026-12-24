package com.nyx.nyxchat.ui.settings.family

import com.nyx.nyxchat.domain.pay.FamilySlots
import com.nyx.nyxchat.domain.pay.SlotsResult
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class FamilySlotsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    @Test
    fun `an add that may cancel other codes is asked first, and only the confirmed one is sent`() = runTest(main.testDispatcher) {
        val slots = mock<FamilySlots> {
            onBlocking { list() } doReturn emptyList()
            onBlocking { add(false) } doReturn SlotsResult.Unconfirmed
            onBlocking { add(true) } doReturn SlotsResult.Done(listOf("code"))
        }
        val viewModel = FamilySlotsViewModel(slots)

        viewModel.add()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.adding)

        viewModel.dismissAdd()
        advanceUntilIdle()
        assertFalse(viewModel.state.value.adding)
        verify(slots, never()).add(true)

        viewModel.confirmAdd()
        advanceUntilIdle()
        assertEquals(FamilyUiState(codes = listOf("code")), viewModel.state.value)
    }

    @Test
    fun `a removal says that it may cancel other codes only while this phone may not know them all`() = runTest(main.testDispatcher) {
        for (knowsAll in listOf(false, true)) {
            val viewModel = FamilySlotsViewModel(
                mock {
                    onBlocking { list() } doReturn listOf("code")
                    onBlocking { knowsAll() } doReturn knowsAll
                },
            )

            viewModel.askRemove("code")
            advanceUntilIdle()

            assertEquals(FamilyUiState(codes = listOf("code"), removing = "code", removingCancelsOthers = !knowsAll), viewModel.state.value)
        }
    }
}
