package com.nyx.nyxchat.ui.settings.tor

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.domain.devices.RelinkAtMaximum
import com.nyx.nyxchat.domain.devices.RelinkNeed
import com.nyx.nyxchat.domain.devices.RelinkOnRaise
import com.nyx.nyxchat.domain.push.FakeBackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.push.usecase.GetBackgroundDeliverySettingUseCase
import com.nyx.nyxchat.domain.push.usecase.ObserveDistributorInstalledUseCase
import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.FakeTorRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorFailure
import com.nyx.nyxchat.domain.tor.model.TorState
import com.nyx.nyxchat.domain.tor.usecase.ApplyTorBridgesUseCase
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import com.nyx.nyxchat.domain.tor.usecase.GetTorBridgesUseCase
import com.nyx.nyxchat.domain.tor.usecase.IsTorForAllAvailableUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObservePrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorRouteUseCase
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorStateUseCase
import com.nyx.nyxchat.domain.tor.usecase.ReleaseTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.ResetTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.StartTorUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [TorSettingsViewModel]: what the Tor screen shows for every state of the client, the bridge
 * choice it saves and checks, the start on Apply, the start on open only when it is no direct attempt, and Reset behind its
 * confirmation. The repository is [FakeTorRepository]; the confirmed work runs in an app-scoped
 * scope of its own, as in production, so cancelling the screen's scope does not stop it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorSettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val repository = FakeTorRepository()
    private val routes = FakeMediatorRouteRepository()
    private val push: PushRegistrationRepository = mock()
    private val deliveryChoice = FakeBackgroundDeliverySettingRepository()
    private val stayConnected = FakeStayConnectedRepository()
    private val progress = object : RebindProgressSource {
        var now = RebindProgress(0, 0)

        override suspend fun progress() = now
    }
    private val appScope = CoroutineScope(UnconfinedTestDispatcher())

    @After
    fun tearDown() = appScope.cancel()

    private var isMainDevice = true
    private val mainLevel = StoredMainDeviceLevel(UserPreferences(FakeKeyValueStore()))
    private val linkedDevices = object : LinkedDevices {
        override fun observe() = emptyFlow<List<AccountDevice>>()

        override suspend fun isMain() = isMainDevice
    }

    private val unlinked = mutableListOf<String>()
    private val relinkOnRaise = object : RelinkOnRaise {
        override suspend fun owe(ownDeviceIds: List<String>) {
            unlinked += ownDeviceIds
        }

        override suspend fun finish() = Unit
    }
    private val relink: RelinkAtMaximum = mock { onBlocking { need() } doReturn RelinkNeed() }
    private val pin = PinStepUpTestKit()

    private fun viewModel(scope: CoroutineScope = appScope) = TorSettingsViewModel(
        observeState = ObserveTorStateUseCase(repository),
        observeRoute = ObserveTorRouteUseCase(repository),
        getBridges = GetTorBridgesUseCase(repository),
        applyBridges = ApplyTorBridgesUseCase(repository),
        startTor = StartTorUseCase(repository),
        releaseTor = ReleaseTorUseCase(repository),
        resetTor = ResetTorUseCase(repository),
        observePrivacyLevel = ObservePrivacyLevelUseCase(routes),
        isTorForAllAvailable = IsTorForAllAvailableUseCase(routes),
        setPrivacyLevel = SetPrivacyLevelUseCase(routes, push, SetStayConnectedUseCase(stayConnected), devices = { linkedDevices }, mainLevel = { mainLevel }, relink = { relinkOnRaise }),
        relinkAtMaximum = relink,
        pinStepUp = pin.pinStepUp,
        getRebindProgress = GetRebindProgressUseCase(progress),
        getBackgroundDelivery = GetBackgroundDeliverySettingUseCase(deliveryChoice),
        observeDistributorInstalled = ObserveDistributorInstalledUseCase(deliveryChoice),
        appScope = scope,
    )

    @Test
    fun `should follow whether a push app is installed`() = runTest {
        val viewModel = viewModel()
        assertTrue(viewModel.uiState.value.distributorInstalled)

        deliveryChoice.distributorInstalled.value = false
        assertFalse(viewModel.uiState.value.distributorInstalled)

        deliveryChoice.distributorInstalled.value = true
        assertTrue(viewModel.uiState.value.distributorInstalled)
    }

    @Test
    fun `should read what Google's push can do, and leave it unknown when the read fails`() = runTest {
        deliveryChoice.googlePush = GooglePush.ABSENT
        assertEquals(GooglePush.ABSENT, viewModel().uiState.value.googlePush)

        deliveryChoice.batteryFailure = IllegalStateException("no power manager")
        assertNull(viewModel().uiState.value.googlePush)
    }

    // the battery prompt

    @Test
    fun `a battery check that fails does not turn a level that was applied into a failure`() = runTest {
        routes.startAt(PrivacyLevel.STANDARD)
        deliveryChoice.batteryFailure = IllegalStateException("no power manager")
        val viewModel = viewModel()

        viewModel.onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)
        viewModel.onLevelConfirmed()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.batteryPromptPending)
    }

    @Test
    fun `entering Maximum asks for background activity once when the system may freeze the app`() = runTest {
        data class Case(val to: PrivacyLevel, val restricted: Boolean, val prompt: Boolean)
        listOf(
            Case(PrivacyLevel.MAXIMUM, restricted = true, prompt = true),
            Case(PrivacyLevel.MAXIMUM, restricted = false, prompt = false),
            Case(PrivacyLevel.TOR, restricted = true, prompt = false),
        ).forEach { case ->
            routes.startAt(PrivacyLevel.STANDARD)
            deliveryChoice.batteryRestricted = case.restricted
            val viewModel = viewModel()

            viewModel.onPrivacyLevelSelected(case.to)
            if (case.to.maxAnonymity) viewModel.onLevelConfirmed()
            advanceUntilIdle()

            assertEquals("$case", case.prompt, viewModel.uiState.value.batteryPromptPending)
            viewModel.onBatteryPromptShown()
            assertFalse("$case", viewModel.uiState.value.batteryPromptPending)
        }
    }

    @Test
    fun `a linked device that picks a level below its main device is told where to lower it, and nothing changes`() = runTest {
        isMainDevice = false
        mainLevel.remember(PrivacyLevel.MAXIMUM, 1)
        listOf(PrivacyLevel.MAXIMUM to PrivacyLevel.TOR, PrivacyLevel.TOR to PrivacyLevel.STANDARD).forEach { (from, to) ->
            routes.startAt(from)
            val viewModel = viewModel()

            viewModel.onPrivacyLevelSelected(to)
            advanceUntilIdle()

            assertTrue("$from to $to", viewModel.uiState.value.showLowerOnMain)
            assertNull("$from to $to", viewModel.uiState.value.pendingLevel)
            assertNull("$from to $to", viewModel.uiState.value.notice)
            assertEquals("$from to $to", from, routes.privacyLevel.value)
            viewModel.onLowerOnMainDismissed()
            assertFalse("$from to $to", viewModel.uiState.value.showLowerOnMain)
        }
    }

    // the status

    @Test
    fun `every state of Tor is the state of the screen`() = runTest {
        val viewModel = viewModel()
        val states = listOf(
            TorState.Off,
            TorState.Connecting(0),
            TorState.Connecting(63),
            TorState.Connected,
            TorState.Failed(TorFailure.OFFLINE),
            TorState.Failed(TorFailure.BLOCKED),
            TorState.Failed(TorFailure.CLOCK_SKEWED),
            TorState.Failed(TorFailure.BRIDGE),
            TorState.Failed(TorFailure.UNAVAILABLE),
            TorState.Failed(TorFailure.OTHER),
        )

        states.forEach { state ->
            repository.current.value = state
            assertEquals(state, viewModel.uiState.value.torState)
        }
    }

    @Test
    fun `the screen starts from the saved choice`() {
        repository.saved = TorBridgeConfig("webtunnel 192.0.2.1:443 ${"A".repeat(40)}")

        val state = viewModel().uiState.value

        assertTrue(state.hasSavedLines)
        assertFalse(state.linesDirty)
        assertEquals(repository.saved.webtunnelLines, state.webtunnelLines)
        assertFalse(state.linesInvalid)
        assertNull(state.notice)
    }

    @Test
    fun `opening the screen above Standard starts Tor, once, with no wait for it`() = runTest {
        routes.startAt(PrivacyLevel.TOR)

        viewModel()

        assertEquals(listOf("start"), repository.calls)
    }

    @Test
    fun `opening the screen with Tor already running or failed asks for a start, to wake it`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        listOf(TorState.Connecting(10), TorState.Connected, TorState.Failed(TorFailure.BLOCKED)).forEach { running ->
            repository.calls.clear()
            repository.current.value = running

            viewModel()

            assertEquals(running.toString(), listOf("start"), repository.calls)
        }
    }

    @Test
    fun `at Standard the screen starts no Tor, and Apply only saves`() = runTest {
        repository.current.value = TorState.Connected
        val viewModel = viewModel()
        assertEquals(emptyList<String>(), repository.calls)

        viewModel.onLinesChanged("webtunnel good line")
        viewModel.onApplyClicked()
        viewModel.onCleared()
        advanceUntilIdle()

        assertEquals(listOf("apply"), repository.calls)
        assertEquals(TorSettingsNotice.LINES_SAVED, viewModel.uiState.value.notice)
    }

    @Test
    fun `a change of level while the screen is open starts Tor or ends its hold to match`() = runTest {
        viewModel()

        routes.startAt(PrivacyLevel.TOR)
        assertEquals(listOf("start"), repository.calls)

        routes.startAt(PrivacyLevel.STANDARD)
        assertEquals(listOf("start", "release"), repository.calls)
    }

    @Test
    fun `leaving the screen releases its hold on Tor, once, and starts nothing`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val viewModel = viewModel()
        repository.calls.clear()

        viewModel.onCleared()
        advanceUntilIdle()

        assertEquals(listOf("release"), repository.calls)
    }

    @Test
    fun `cancelling the screen's scope alone releases nothing, only leaving it does`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val viewModel = viewModel()
        repository.calls.clear()

        viewModel.viewModelScope.cancel()
        advanceUntilIdle()

        assertEquals(emptyList<String>(), repository.calls)
    }

    @Test
    fun `a start that was still queued when the screen was left never runs`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        // Given - the screen's own start waits in a scope that has not run it yet
        val queued = CoroutineScope(StandardTestDispatcher(testScheduler))
        val viewModel = viewModel(queued)

        // When
        viewModel.onCleared()
        advanceUntilIdle()

        // Then - Tor was never asked to run, so there is nothing to release
        assertEquals(emptyList<String>(), repository.calls)
        queued.cancel()
    }

    @Test
    fun `a start in flight when the screen is left is released after it, once`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        // Given - a start held open, the screen left meanwhile
        val gate = CompletableDeferred<Unit>()
        repository.startGate = gate
        val viewModel = viewModel()

        // When
        viewModel.onCleared()
        advanceUntilIdle()
        assertEquals("the release waits for the start that is running", listOf("start"), repository.calls)
        gate.complete(Unit)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("start", "release"), repository.calls)
        assertSame(repository.startedScreens.single(), repository.releasedScreens.single())
    }

    @Test
    fun `a release that fails is logged and nothing else happens`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        repository.failRelease = IllegalStateException("no")
        val viewModel = viewModel()
        repository.calls.clear()

        viewModel.onCleared()
        advanceUntilIdle()

        assertEquals(listOf("release"), repository.calls)
    }

    @Test
    fun `a start that fails says nothing and leaves the screen usable`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        repository.failStart = IllegalStateException("no")

        val viewModel = viewModel()

        assertNull(viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.isApplying)
    }

    // the choice

    @Test
    fun `lines are kept only when Apply is pressed, and Apply shows only while the draft differs`() {
        val viewModel = viewModel()
        assertFalse(viewModel.uiState.value.linesDirty)

        viewModel.onLinesChanged("webtunnel good line")
        assertTrue(viewModel.uiState.value.linesDirty)
        assertEquals(TorBridgeConfig(), repository.saved)

        viewModel.onApplyClicked()

        assertEquals(TorBridgeConfig("webtunnel good line"), repository.saved)
        assertEquals(TorSettingsNotice.LINES_SAVED, viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.linesDirty)
        assertFalse(viewModel.uiState.value.isApplying)

        viewModel.onLinesChanged("  webtunnel good line \n")
        assertFalse("a trailing space is no change", viewModel.uiState.value.linesDirty)
    }

    @Test
    fun `clearing the lines and applying removes them`() {
        repository.saved = TorBridgeConfig("webtunnel good line")
        val viewModel = viewModel()

        viewModel.onLinesChanged("")
        viewModel.onApplyClicked()

        assertEquals(TorBridgeConfig(), repository.saved)
        assertEquals(TorSettingsNotice.LINES_REMOVED, viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.hasSavedLines)
    }

    @Test
    fun `a line that is refused shows an inline error, saves nothing and clears when the text changes`() {
        val viewModel = viewModel()
        viewModel.onLinesChanged("bad line")

        viewModel.onApplyClicked()

        assertTrue(viewModel.uiState.value.linesInvalid)
        assertNull(viewModel.uiState.value.notice)
        assertEquals(TorBridgeConfig(), repository.saved)
        assertFalse(viewModel.uiState.value.isApplying)

        viewModel.onLinesChanged("webtunnel better line")
        assertFalse(viewModel.uiState.value.linesInvalid)
    }

    @Test
    fun `Use Snowflake instead drops the saved lines`() {
        repository.saved = TorBridgeConfig("webtunnel saved line")
        val viewModel = viewModel()

        viewModel.onUseSnowflakeClicked()

        assertEquals(TorBridgeConfig(), repository.saved)
        assertEquals(TorSettingsNotice.LINES_REMOVED, viewModel.uiState.value.notice)
    }

    // apply

    @Test
    fun `an apply that fails says so and can be tried again`() {
        routes.startAt(PrivacyLevel.TOR)
        val viewModel = viewModel()
        repository.current.value = TorState.Connected
        repository.failApply = IllegalStateException("no")

        viewModel.onApplyClicked()

        assertEquals(TorSettingsNotice.FAILED, viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.isApplying)
    }

    @Test
    fun `a second press while the first apply runs does nothing`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val viewModel = viewModel()
        repository.current.value = TorState.Connected
        val gate = CompletableDeferred<Unit>()
        repository.applyGate = gate
        repository.calls.clear()
        viewModel.onLinesChanged("webtunnel good line")

        viewModel.onApplyClicked()
        assertTrue(viewModel.uiState.value.isApplying)
        viewModel.onApplyClicked()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("apply"), repository.calls)
        assertFalse(viewModel.uiState.value.isApplying)
    }

    // reset

    @Test
    fun `reset asks first and wipes nothing until it is confirmed`() {
        val viewModel = viewModel()
        repository.calls.clear()

        viewModel.onResetClicked()

        assertTrue(viewModel.uiState.value.showResetConfirm)
        assertEquals(emptyList<String>(), repository.calls)

        viewModel.onResetDismissed()

        assertFalse(viewModel.uiState.value.showResetConfirm)
        assertEquals(emptyList<String>(), repository.calls)
    }

    @Test
    fun `a confirmed reset wipes once and says so`() {
        val viewModel = viewModel()
        repository.calls.clear()
        viewModel.onResetClicked()

        viewModel.onResetConfirmed()

        assertEquals(listOf("reset"), repository.calls)
        assertFalse(viewModel.uiState.value.showResetConfirm)
        assertFalse(viewModel.uiState.value.isResetting)
        assertEquals(TorSettingsNotice.RESET, viewModel.uiState.value.notice)
    }

    @Test
    fun `a reset that fails says so`() {
        val viewModel = viewModel()
        repository.failReset = IllegalStateException("no")
        viewModel.onResetClicked()

        viewModel.onResetConfirmed()

        assertEquals(TorSettingsNotice.FAILED, viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.isResetting)
    }

    @Test
    fun `a confirmed reset still finishes when the screen goes away`() = runTest {
        val gate = CompletableDeferred<Unit>()
        repository.resetGate = gate
        val viewModel = viewModel()
        viewModel.onResetClicked()
        viewModel.onResetConfirmed()

        viewModel.viewModelScope.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(TorSettingsNotice.RESET, viewModel.uiState.value.notice)
    }

    // the privacy level

    @Test
    fun `the selector shows the stored level and the build's availability`() {
        routes.isAvailable = false
        assertFalse(viewModel().uiState.value.torForAllAvailable)

        routes.isAvailable = true
        val viewModel = viewModel()
        assertTrue(viewModel.uiState.value.torForAllAvailable)
        assertEquals(PrivacyLevel.STANDARD, viewModel.uiState.value.privacyLevel)
        routes.startAt(PrivacyLevel.MAXIMUM)
        assertEquals(PrivacyLevel.MAXIMUM, viewModel.uiState.value.privacyLevel)
    }

    @Test
    fun `a level is applied once, and still finishes when the screen goes away`() = runTest {
        val viewModel = viewModel()

        viewModel.onPrivacyLevelSelected(PrivacyLevel.TOR)
        viewModel.onPrivacyLevelSelected(PrivacyLevel.TOR)
        viewModel.viewModelScope.cancel()
        advanceUntilIdle()

        assertEquals(listOf(PrivacyLevel.TOR), routes.calls)
        assertEquals(PrivacyLevel.TOR, viewModel.uiState.value.privacyLevel)
        assertFalse(viewModel.uiState.value.isSwitchingRoute)
        assertNull(viewModel.uiState.value.notice)
    }

    @Test
    fun `a build with no onion address ignores a press on a level above standard`() {
        routes.isAvailable = false
        val viewModel = viewModel()

        viewModel.onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)

        assertEquals(emptyList<PrivacyLevel>(), routes.calls)
    }

    @Test
    fun `the confirmation of Maximum names the devices to be unlinked, and only confirming with the PIN unlinks them`() = runTest {
        val need = RelinkNeed(listOf(OwnDevice("d1", "Tablet", "android", false, "did:peer:l1", "did:peer:l2")))
        whenever(relink.need()).thenReturn(need)
        routes.startAt(PrivacyLevel.STANDARD)
        val viewModel = viewModel()

        viewModel.onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()
        assertEquals(need, viewModel.uiState.value.relink)
        viewModel.onLevelDismissed()
        viewModel.onLevelConfirmed()
        advanceUntilIdle()
        assertEquals(emptyList<String>(), unlinked)
        assertEquals(PrivacyLevel.STANDARD, routes.privacyLevel.value)

        viewModel.onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()
        viewModel.onLevelConfirmed()
        viewModel.stepUp.dismiss()
        advanceUntilIdle()
        // Closed without the PIN: nothing changed and the question is still there
        assertEquals(emptyList<String>(), unlinked)
        assertEquals(PrivacyLevel.STANDARD, routes.privacyLevel.value)
        assertEquals(PrivacyLevel.MAXIMUM, viewModel.uiState.value.pendingLevel)

        viewModel.onLevelConfirmed()
        viewModel.stepUp.typePin()
        advanceUntilIdle()

        assertEquals(listOf("d1"), unlinked)
        assertEquals(PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
    }

    @Test
    fun `what a change could not do is told, and the level is the one that holds`() = runTest {
        data class Case(val from: PrivacyLevel, val to: PrivacyLevel, val setup: () -> Unit, val notice: TorSettingsNotice, val level: PrivacyLevel)
        listOf(
            Case(PrivacyLevel.STANDARD, PrivacyLevel.TOR, { routes.raiseUnstored = true }, TorSettingsNotice.ROUTE_NOT_SAVED, PrivacyLevel.TOR),
            Case(PrivacyLevel.TOR, PrivacyLevel.STANDARD, { routes.lowerFails = true }, TorSettingsNotice.ROUTE_NOT_CHANGED, PrivacyLevel.TOR),
        ).forEach { case ->
            routes.startAt(case.from)
            routes.raiseUnstored = false
            routes.lowerFails = false
            case.setup()
            val viewModel = viewModel()

            viewModel.onPrivacyLevelSelected(case.to)
            viewModel.onLevelConfirmed()
            advanceUntilIdle()

            assertEquals(case.notice, viewModel.uiState.value.notice)
            assertEquals(case.level, viewModel.uiState.value.privacyLevel)
            assertFalse(viewModel.uiState.value.isSwitchingRoute)
        }
    }

    @Test
    fun `the progress of the chat move is read while the level is Maximum`() = runTest {
        progress.now = RebindProgress(12, 50, waiting = 3)
        val viewModel = viewModel()

        viewModel.onPrivacyLevelSelected(PrivacyLevel.MAXIMUM)
        viewModel.onLevelConfirmed()
        advanceUntilIdle()

        assertEquals(12, viewModel.uiState.value.chatsMoved)
        assertEquals(50, viewModel.uiState.value.chatsTotal)
        assertEquals(3, viewModel.uiState.value.chatsWaiting)
    }

    @Test
    fun `the settings count every chat, and say when only the quiet ones are left`() = runTest {
        for ((moved, quietOnly) in listOf(3 to false, 4 to true)) {
            progress.now = RebindProgress(moved, 5, quiet = 1)
            val viewModel = viewModel()

            viewModel.refreshProgress()

            assertEquals(moved, viewModel.uiState.value.chatsMoved)
            assertEquals(5, viewModel.uiState.value.chatsTotal)
            assertEquals(quietOnly, viewModel.uiState.value.chatsQuiet)
        }
    }

    @Test
    fun `a move into or out of Maximum asks first, and the others change at once`() = runTest {
        data class Case(val from: PrivacyLevel, val to: PrivacyLevel, val asks: Boolean)
        listOf(
            Case(PrivacyLevel.STANDARD, PrivacyLevel.TOR, false),
            Case(PrivacyLevel.TOR, PrivacyLevel.STANDARD, false),
            Case(PrivacyLevel.STANDARD, PrivacyLevel.MAXIMUM, true),
            Case(PrivacyLevel.TOR, PrivacyLevel.MAXIMUM, true),
            Case(PrivacyLevel.MAXIMUM, PrivacyLevel.TOR, true),
            Case(PrivacyLevel.MAXIMUM, PrivacyLevel.STANDARD, true),
        ).forEach { case ->
            routes.startAt(case.from)
            routes.calls.clear()
            val viewModel = viewModel()

            viewModel.onPrivacyLevelSelected(case.to)
            advanceUntilIdle()

            if (case.asks) {
                assertEquals(case.to, viewModel.uiState.value.pendingLevel)
                assertEquals(emptyList<PrivacyLevel>(), routes.calls)
                viewModel.onLevelDismissed()
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.pendingLevel)
                assertEquals(emptyList<PrivacyLevel>(), routes.calls)
                viewModel.onPrivacyLevelSelected(case.to)
                viewModel.onLevelConfirmed()
                advanceUntilIdle()
            } else {
                assertNull(viewModel.uiState.value.pendingLevel)
            }
            assertEquals(listOf(case.to), routes.calls)
            assertEquals(case.to, viewModel.uiState.value.privacyLevel)
        }
    }

    // what is printed

    @Test
    fun `the state prints no bridge line`() {
        val viewModel = viewModel()
        viewModel.onLinesChanged("webtunnel 192.0.2.1:443 ${"A".repeat(40)}")

        assertFalse(viewModel.uiState.value.toString().contains("192.0.2.1"))
    }

    @Test
    fun `after a failed apply the field shows what the store holds`() {
        val viewModel = viewModel()
        repository.failApplyAfterSaving = true
        viewModel.onLinesChanged("webtunnel good line")

        viewModel.onApplyClicked()

        assertEquals("webtunnel good line", repository.saved.webtunnelLines)
        assertTrue(viewModel.uiState.value.hasSavedLines)
        assertFalse(viewModel.uiState.value.linesDirty)
        assertEquals(TorSettingsNotice.FAILED, viewModel.uiState.value.notice)
    }
}
