package com.nyx.nyxchat.ui.privacylevel

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.ui.Destinations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** [PrivacyLevelSetupViewModel]: no level preselected, Continue off until a tap, a failed write stays on the step. */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyLevelSetupViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val routes = FakeMediatorRouteRepository(chosen = false)
    private val delivery: BackgroundDeliverySettingRepository = mock()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val flow = RestoreFlowStore()
    private val sessionOpen = MutableStateFlow(false)
    private val authState: AuthenticationStateManager = mock { on { isAuthenticated } doReturn sessionOpen }

    private fun viewModel(routes: FakeMediatorRouteRepository = this.routes) = PrivacyLevelSetupViewModel(
        ChooseInitialPrivacyLevelUseCase(routes, mock<PushRegistrationRepository>(), SetStayConnectedUseCase(FakeStayConnectedRepository())),
        GetBackgroundDeliverySettingUseCase(delivery),
        flow,
        SetPrivacyLevelUseCase(routes, mock(), SetStayConnectedUseCase(FakeStayConnectedRepository())),
        authState,
    )

    @Test
    fun `no level is selected and Continue is off until one is tapped`() {
        val viewModel = viewModel()

        assertNull(viewModel.uiState.value.selected)
        assertFalse(viewModel.uiState.value.canContinue)

        viewModel.onLevelSelected(PrivacyLevel.TOR)

        assertEquals(PrivacyLevel.TOR, viewModel.uiState.value.selected)
        assertTrue(viewModel.uiState.value.canContinue)
        assertFalse(routes.isLevelChosen)
    }

    @Test
    fun `the step leads on to the code for a joining device and to the appearance step otherwise`() {
        listOf(
            null to Destinations.APPEARANCE_SETUP,
            RestoreMode.FromFile to Destinations.APPEARANCE_SETUP,
            RestoreMode.FromTransfer to Destinations.APPEARANCE_SETUP,
            RestoreMode.LinkDevice to Destinations.LINK_JOIN,
        ).forEach { (mode, route) ->
            if (mode == null) flow.clear() else flow.choose(mode)
            assertEquals("$mode", route, viewModel().nextRoute)
        }
    }

    @Test
    fun `Continue stores the tapped level, each of the three`() = runTest(dispatcher) {
        PrivacyLevel.entries.forEach { level ->
            val routes = FakeMediatorRouteRepository(chosen = false)
            val viewModel = viewModel(routes)
            viewModel.onLevelSelected(level)

            viewModel.onContinueClicked()
            dispatcher.scheduler.advanceUntilIdle()

            assertTrue("$level", routes.isLevelChosen && routes.privacyLevel.value == level)
            assertTrue(viewModel.uiState.value.done)
        }
    }

    @Test
    fun `with a session open Continue changes the level and moves the connection, and is no first choice`() = runTest(dispatcher) {
        val routes = FakeMediatorRouteRepository()
        routes.startAt(PrivacyLevel.STANDARD)
        sessionOpen.value = true
        val viewModel = viewModel(routes)
        viewModel.onLevelSelected(PrivacyLevel.TOR)

        viewModel.onContinueClicked()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.isReturn)
        assertEquals(listOf(PrivacyLevel.TOR), routes.calls)
        assertTrue(viewModel.uiState.value.done)
    }

    @Test
    fun `a failed write stays on the step and can be tried again`() = runTest(dispatcher) {
        routes.firstChoiceFails = true
        val viewModel = viewModel()
        viewModel.onLevelSelected(PrivacyLevel.STANDARD)

        viewModel.onContinueClicked()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.failed)
        assertFalse(viewModel.uiState.value.done)
        assertFalse(routes.isLevelChosen)

        routes.firstChoiceFails = false
        viewModel.onContinueClicked()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.uiState.value.done)
        assertFalse(viewModel.uiState.value.failed)
    }

    @Test
    fun `Maximum asks once to run without battery limits when the system restricts the app, other levels never do`() = runTest(dispatcher) {
        whenever(delivery.isDeliveryPossible()).thenReturn(true)
        whenever(delivery.googlePush()).thenReturn(GooglePush.AVAILABLE)
        whenever(delivery.isBatteryRestricted()).thenReturn(true)
        listOf(PrivacyLevel.STANDARD to false, PrivacyLevel.TOR to false, PrivacyLevel.MAXIMUM to true).forEach { (level, prompt) ->
            val viewModel = viewModel(FakeMediatorRouteRepository(chosen = false))
            viewModel.onLevelSelected(level)

            viewModel.onContinueClicked()
            dispatcher.scheduler.advanceUntilIdle()

            assertEquals("$level", prompt, viewModel.uiState.value.batteryPromptPending)
        }
    }

    @Test
    fun `reads what Google's push can do, and leaves it unknown when the read fails`() = runTest(dispatcher) {
        whenever(delivery.isDeliveryPossible()).thenReturn(false)
        whenever(delivery.isBatteryRestricted()).thenReturn(false)
        whenever(delivery.googlePush()).thenReturn(GooglePush.ABSENT)
        val known = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(GooglePush.ABSENT, known.uiState.value.googlePush)

        whenever(delivery.googlePush()).thenThrow(IllegalStateException("no play services probe"))
        val unknown = viewModel()
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(unknown.uiState.value.googlePush)
    }

    @Test
    fun `a build with no onion address offers Standard alone`() {
        val routes = FakeMediatorRouteRepository(chosen = false).apply { isAvailable = false }

        assertEquals(listOf(PrivacyLevel.STANDARD), viewModel(routes).uiState.value.levels)
    }
}
