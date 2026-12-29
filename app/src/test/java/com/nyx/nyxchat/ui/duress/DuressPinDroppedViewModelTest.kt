package com.nyx.nyxchat.ui.duress

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.security.usecase.DuressPinDroppedUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.io.IOException

class DuressPinDroppedViewModelTest {
    private val locked = MutableStateFlow(false)
    private val auth = mock<AuthenticationStateManager> {
        on { isLocked } doReturn locked
        on { isAuthenticated } doReturn MutableStateFlow(true)
    }
    private val calls = mock<CallController> { on { state } doReturn MutableStateFlow(CallState()) }
    private val security = mock<SecurityRepository> {
        onBlocking { isDuressPinDropped() } doReturn true
        onBlocking { acknowledgeDuressPinDropped() } doSuspendableAnswer { throw IOException("disk") }
    }

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = DuressPinDroppedViewModel(DuressPinDroppedUseCase(security), auth, calls)

    @Test
    fun `waits for the app lock, and a dismissed notice comes back at the next unlock`() = runTest {
        locked.value = true
        val viewModel = viewModel()
        assertFalse(viewModel.visible.first())
        locked.value = false
        assertTrue(viewModel.visible.first())

        viewModel.dismiss()

        assertFalse(viewModel.visible.first())
        verify(security, never()).acknowledgeDuressPinDropped()
        assertTrue(viewModel().visible.first())
    }

    @Test
    fun `Done acknowledges the notice, and a failure to store that closes the sheet all the same`() = runTest {
        val viewModel = viewModel()

        viewModel.confirm()

        verify(security).acknowledgeDuressPinDropped()
        assertFalse(viewModel.visible.first())
    }
}
