package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import com.nyx.nyxchat.domain.transfer.RetireDeviceUseCase
import com.nyx.nyxchat.domain.transfer.usecase.ObserveAccountSupersededUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
class SupersededViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val flag = MutableStateFlow(true)
    private val retire: RetireDeviceUseCase = mock()
    private lateinit var viewModel: SupersededViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val repository = object : AccountSupersededRepository {
            override val isSuperseded: StateFlow<Boolean> = flag

            override fun markSuperseded() {
                flag.value = true
            }
        }
        viewModel = SupersededViewModel(ObserveAccountSupersededUseCase(repository), Provider { retire })
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the screen follows the persistent flag`() {
        assertTrue(viewModel.isSuperseded.value)
    }

    @Test
    fun `the button asks first and erases nothing`() = runTest(dispatcher) {
        viewModel.onEraseClicked()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.confirming)
        verify(retire, never()).invoke()
    }

    @Test
    fun `dismissing the question erases nothing and closes it`() = runTest(dispatcher) {
        viewModel.onEraseClicked()
        viewModel.onEraseDismissed()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.confirming)
        verify(retire, never()).invoke()
    }

    @Test
    fun `confirming erases the phone`() = runTest(dispatcher) {
        viewModel.onEraseClicked()
        viewModel.onEraseConfirmed()
        assertTrue(viewModel.uiState.value.isErasing)
        advanceUntilIdle()

        verify(retire).invoke()
    }

    @Test
    fun `a second confirmation while erasing does nothing`() = runTest(dispatcher) {
        viewModel.onEraseConfirmed()
        viewModel.onEraseConfirmed()
        advanceUntilIdle()

        verify(retire, times(1)).invoke()
    }

    @Test
    fun `a failed erase can be tried again`() = runTest(dispatcher) {
        var attempts = 0
        whenever(retire.invoke()).doSuspendableAnswer {
            attempts++
            if (attempts == 1) throw IllegalStateException("disk")
        }

        viewModel.onEraseConfirmed()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.eraseFailed)
        assertFalse(viewModel.uiState.value.isErasing)

        viewModel.onEraseClicked()
        viewModel.onEraseConfirmed()
        advanceUntilIdle()
        assertEquals(2, attempts)
    }
}
