package com.nyx.nyxchat.ui.update

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.model.UpdateLevel
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateDismissals
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import com.nyx.nyxchat.domain.version.usecase.CheckFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.CompleteFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.DismissUpdateVersionUseCase
import com.nyx.nyxchat.domain.version.usecase.GetDismissedUpdateVersionUseCase
import com.nyx.nyxchat.domain.version.usecase.GetUpdateChannelUseCase
import com.nyx.nyxchat.domain.version.usecase.ObserveFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.version.usecase.StartFlexibleUpdateUseCase
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveSoftUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * What the chat list's update banner shows: a flexible update only while the mediator takes this
 * build, a dismissal kept per version code, the restart prompt once the download is done, and the
 * required update winning over all of it. The use cases are the real ones, over a fake of Play and
 * of the dismissals.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FlexibleUpdateViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val updateRequired = MutableStateFlow<UpdateRequired?>(null)
    private val webSocketRepository: WebSocketRepository = mock()
    private val play = FakeFlexiblePlay()
    private val dismissals = FakeDismissals()
    private val launcher: ActivityResultLauncher<IntentSenderRequest> = mock()
    private var opened = 0
    private val softUpdate = MutableStateFlow<SoftUpdate?>(null)
    private var channel: UpdateChannel = UpdateChannel.Play

    private fun viewModel(): FlexibleUpdateViewModel {
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(webSocketRepository.softUpdate).thenReturn(softUpdate)
        return FlexibleUpdateViewModel(
            observeUpdateRequiredUseCase = ObserveUpdateRequiredUseCase(webSocketRepository),
            observeFlexibleUpdateUseCase = ObserveFlexibleUpdateUseCase(play),
            observeSoftUpdateUseCase = ObserveSoftUpdateUseCase(webSocketRepository),
            getUpdateChannelUseCase = GetUpdateChannelUseCase(UpdateChannelProvider { channel }),
            getDismissedUpdateVersionUseCase = GetDismissedUpdateVersionUseCase(dismissals),
            checkFlexibleUpdateUseCase = CheckFlexibleUpdateUseCase(play),
            startFlexibleUpdateUseCase = StartFlexibleUpdateUseCase(play),
            completeFlexibleUpdateUseCase = CompleteFlexibleUpdateUseCase(play),
            dismissUpdateVersionUseCase = DismissUpdateVersionUseCase(dismissals),
        )
    }

    @Test
    fun `shows nothing while Play lists no newer build`() {
        assertEquals(FlexibleUpdate.None, viewModel().banner.value)
    }

    @Test
    fun `offers the update when Play lists one and the mediator takes this build`() {
        val viewModel = viewModel()

        play.state.value = FlexibleUpdate.Available(58)

        assertEquals(FlexibleUpdate.Available(58), viewModel.banner.value)
    }

    @Test
    fun `asks Play when the list comes on screen`() {
        val viewModel = viewModel()

        viewModel.refresh()

        assertEquals(1, play.checks)
    }

    @Test
    fun `the required update wins, so the banner hides and Play is not asked for a flexible one`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)

        updateRequired.value = UpdateRequired(minClient = 58)
        viewModel.refresh()

        assertEquals(FlexibleUpdate.None, viewModel.banner.value)
        assertEquals(0, play.checks)
    }

    @Test
    fun `the banner comes back when the mediator takes the build again`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)
        updateRequired.value = UpdateRequired(minClient = 58)

        updateRequired.value = null

        assertEquals(FlexibleUpdate.Available(58), viewModel.banner.value)
    }

    @Test
    fun `the required update hides the restart prompt as well`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Downloaded(58)

        updateRequired.value = UpdateRequired(minClient = null)

        assertEquals(FlexibleUpdate.None, viewModel.banner.value)
    }

    @Test
    fun `a dismissed version stays hidden, also for a new view model`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)

        viewModel.onDismissed()

        assertEquals(FlexibleUpdate.None, viewModel.banner.value)
        assertEquals(58, dismissals.dismissed)
        assertEquals(FlexibleUpdate.None, viewModel().banner.value)
    }

    @Test
    fun `a newer version shows the banner again after a dismissal`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)
        viewModel.onDismissed()

        play.state.value = FlexibleUpdate.Available(59)

        assertEquals(FlexibleUpdate.Available(59), viewModel.banner.value)
    }

    @Test
    fun `a dismissed version stays hidden through its download and restart prompt`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)
        viewModel.onDismissed()

        play.state.value = FlexibleUpdate.Downloaded(58)

        assertEquals(FlexibleUpdate.None, viewModel.banner.value)
    }

    @Test
    fun `Update starts Play's flexible flow through the launcher`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)

        viewModel.onUpdateTapped(launcher) { opened++ }

        assertEquals(listOf(launcher), play.launchers)
    }

    @Test
    fun `Update does nothing once the download has started`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Downloading(58)

        viewModel.onUpdateTapped(launcher) { opened++ }

        assertEquals(emptyList<ActivityResultLauncher<IntentSenderRequest>>(), play.launchers)
    }

    @Test
    fun `shows the download, then the restart prompt, and Restart installs the update`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Downloading(58)
        assertEquals(FlexibleUpdate.Downloading(58), viewModel.banner.value)

        play.state.value = FlexibleUpdate.Downloaded(58)
        assertEquals(FlexibleUpdate.Downloaded(58), viewModel.banner.value)
        viewModel.onRestartTapped()

        assertEquals(1, play.completed)
    }

    @Test
    fun `Restart installs nothing before the download is done`() {
        val viewModel = viewModel()
        play.state.value = FlexibleUpdate.Available(58)

        viewModel.onRestartTapped()

        assertEquals(0, play.completed)
    }

    @Test
    fun `an urgent update shows again in a new view model and cannot be dismissed`() {
        softUpdate.value = SoftUpdate(UpdateLevel.URGENT, 58)
        play.state.value = FlexibleUpdate.Available(58)
        val viewModel = viewModel()

        viewModel.onDismissed()

        assertEquals(true, viewModel.urgent.value)
        assertEquals(FlexibleUpdate.Available(58), viewModel.banner.value)
        assertEquals(0, dismissals.dismissed)
        assertEquals(FlexibleUpdate.Available(58), viewModel().banner.value)
    }

    @Test
    fun `an urgent update is not hidden by a dismissal of an available one`() {
        dismissals.dismissed = 58
        play.state.value = FlexibleUpdate.Available(58)
        softUpdate.value = SoftUpdate(UpdateLevel.URGENT, 58)

        assertEquals(FlexibleUpdate.Available(58), viewModel().banner.value)
    }

    @Test
    fun `the required update hides the urgent flag too`() {
        softUpdate.value = SoftUpdate(UpdateLevel.URGENT, 58)
        val viewModel = viewModel()

        updateRequired.value = UpdateRequired(minClient = 60)

        assertEquals(false, viewModel.urgent.value)
    }

    @Test
    fun `a change of what the mediator announces asks the repository again with it`() {
        val viewModel = viewModel()
        viewModel.refresh()
        val announced = SoftUpdate(UpdateLevel.AVAILABLE, 70)

        softUpdate.value = announced

        assertEquals(listOf<SoftUpdate?>(null, announced), play.checked)
    }

    @Test
    fun `an urgent update announced while the required one still holds is checked once it lifts`() {
        updateRequired.value = UpdateRequired(minClient = 70)
        val viewModel = viewModel()
        val urgent = SoftUpdate(UpdateLevel.URGENT, 70)

        softUpdate.value = urgent
        updateRequired.value = null

        assertEquals(listOf<SoftUpdate?>(urgent), play.checked)
        assertEquals(true, viewModel.urgent.value)
    }

    @Test
    fun `Update opens the link where Play is not the channel or offers nothing, and otherwise starts Play`() {
        val cases = listOf(
            Triple("Play offers", UpdateChannel.Play, true) to 0,
            Triple("Play offers none", UpdateChannel.Play, false) to 1,
            Triple("sideload", UpdateChannel.Sideload, true) to 1,
            Triple("other store", UpdateChannel.Store("org.fdroid.fdroid"), true) to 1,
        )
        cases.forEach { (case, links) ->
            val (name, installedFrom, playStarts) = case
            opened = 0
            channel = installedFrom
            play.starts = playStarts
            play.state.value = FlexibleUpdate.Available(58)

            viewModel().onUpdateTapped(launcher) { opened++ }

            assertEquals(name, links, opened)
        }
    }

    private class FakeFlexiblePlay : FlexibleUpdateRepository {
        val state = MutableStateFlow<FlexibleUpdate>(FlexibleUpdate.None)
        override val flexibleUpdate: StateFlow<FlexibleUpdate> = state
        var checks = 0
        var completed = 0
        val launchers = mutableListOf<ActivityResultLauncher<IntentSenderRequest>>()

        val checked = mutableListOf<SoftUpdate?>()
        var starts = true

        override suspend fun checkFlexibleUpdate(soft: SoftUpdate?) {
            checks++
            checked += soft
        }

        override suspend fun startFlexibleUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean {
            launchers += launcher
            return starts
        }

        override suspend fun completeUpdate() {
            completed++
        }
    }

    private class FakeDismissals : FlexibleUpdateDismissals {
        var dismissed = 0
        override fun dismissedVersionCode(): Int = dismissed
        override fun dismiss(versionCode: Int) {
            if (versionCode > dismissed) dismissed = versionCode
        }
    }
}
