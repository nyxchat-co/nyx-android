package com.nyx.nyxchat.ui.welcome

import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.backup.RestoreNotice
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import com.nyx.nyxchat.domain.transfer.WipeNotice
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeRestoreViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val startDestination: GetStartDestinationUseCase = mock()
    private val flow = RestoreFlowStore()
    private var erased: WipeNotice? = null
    private val erasedNotice = object : ErasedNoticeStore {
        override fun mark(notice: WipeNotice) {
            erased = notice
        }

        override fun consume(): WipeNotice? = erased.also { erased = null }
    }
    private lateinit var viewModel: WelcomeRestoreViewModel

    @Before
    fun setUp() = runTest(dispatcher) {
        Dispatchers.setMain(dispatcher)
        whenever(startDestination.invoke()).thenReturn(GetStartDestinationUseCase.Result(StartDestination.WELCOME))
        viewModel = WelcomeRestoreViewModel(startDestination, flow, erasedNotice, dispatcher, object : PlatformCapabilities {})
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the button opens the choice and dismissing closes it`() {
        viewModel.onRestoreOrTransferClicked()
        assertTrue(viewModel.uiState.value.showChoice)

        viewModel.onChoiceDismissed()
        assertFalse(viewModel.uiState.value.showChoice)
    }

    @Test
    fun `a chosen mode is remembered and the user goes to the PIN setup first`() = runTest(dispatcher) {
        viewModel.onModeChosen(RestoreMode.FromTransfer)
        advanceUntilIdle()

        assertEquals(Destinations.PIN_CODE_SET_UP, viewModel.destinations.first())
        assertEquals(RestoreMode.FromTransfer, flow.mode.value)
    }

    @Test
    fun `on an install that is set up already nothing is remembered and login opens`() = runTest(dispatcher) {
        whenever(startDestination.invoke()).thenReturn(GetStartDestinationUseCase.Result(StartDestination.LOGIN))

        viewModel.onModeChosen(RestoreMode.FromFile)
        advanceUntilIdle()

        assertEquals(Destinations.LOGIN, viewModel.destinations.first())
        assertNull(flow.mode.value)
    }

    @Test
    fun `a failed restore leaves its notice until it is dismissed`() {
        flow.fail(RestoreNotice.Backup(BackupFailure.Corrupt))
        assertEquals(RestoreNotice.Backup(BackupFailure.Corrupt), viewModel.notice.value)

        viewModel.onNoticeDismissed()
        assertNull(viewModel.notice.value)
    }

    @Test
    fun `a restart after the phone was erased says so once`() = runTest(dispatcher) {
        erasedNotice.mark(WipeNotice.PhoneErased)
        val vm = WelcomeRestoreViewModel(startDestination, flow, erasedNotice, dispatcher, object : PlatformCapabilities {})
        advanceUntilIdle()

        assertEquals(RestoreNotice.PhoneErased, vm.notice.value)

        vm.onNoticeDismissed()
        WelcomeRestoreViewModel(startDestination, flow, erasedNotice, dispatcher, object : PlatformCapabilities {})
        advanceUntilIdle()
        assertNull("the note is one-shot", flow.notice.value)
    }

    @Test
    fun `a restart after a join that did not finish says that nothing was kept`() = runTest(dispatcher) {
        erasedNotice.mark(WipeNotice.LinkUnfinished)

        val vm = WelcomeRestoreViewModel(startDestination, flow, erasedNotice, dispatcher, object : PlatformCapabilities {})
        advanceUntilIdle()

        assertEquals(RestoreNotice.LinkUnfinished, vm.notice.value)
    }

    @Test
    fun `welcome offers only the link where the platform makes no account`() {
        assertFalse(viewModel.linkOnly)

        val desktop = object : PlatformCapabilities {
            override val canCreateAccount = false
        }

        assertTrue(WelcomeRestoreViewModel(startDestination, flow, erasedNotice, dispatcher, desktop).linkOnly)
    }
}
