package com.nyx.nyxchat.ui.update

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import com.nyx.nyxchat.domain.version.usecase.GetUpdateChannelUseCase
import com.nyx.nyxchat.domain.version.usecase.StartImmediateUpdateUseCase
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * What the update screens show while the mediator refuses this build: Play's immediate update
 * first, the blocking sheet where Play offers none or the flow ends without an update, and the
 * read-only state the sheet can be dismissed to. The use cases are the real ones, over a fake of
 * Play and a mocked repository that only holds the state flow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateRequiredViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val updateRequired = MutableStateFlow<UpdateRequired?>(null)
    private val webSocketRepository: WebSocketRepository = mock()
    private val play = FakePlay()
    private val launcher: ActivityResultLauncher<IntentSenderRequest> = mock()
    private var channel: UpdateChannel = UpdateChannel.Play
    private val torForAll = MutableStateFlow(false)
    private val route: MediatorRouteRepository = mock()

    private fun viewModel(): UpdateRequiredViewModel {
        whenever(webSocketRepository.updateRequired).thenReturn(updateRequired)
        whenever(route.torForAll).thenReturn(torForAll)
        return UpdateRequiredViewModel(
            observeUpdateRequiredUseCase = ObserveUpdateRequiredUseCase(webSocketRepository),
            startImmediateUpdateUseCase = StartImmediateUpdateUseCase(play),
            observeTorForAllUseCase = ObserveTorForAllUseCase(route),
            getUpdateChannelUseCase = GetUpdateChannelUseCase(UpdateChannelProvider { channel }),
        )
    }

    @Test
    fun `shows nothing while the mediator takes this build`() {
        val viewModel = viewModel()

        assertEquals(UpdateStage.IDLE, viewModel.stage.value)
    }

    @Test
    fun `asks Play as soon as the mediator refuses the build, whether the session or a NACK said so`() {
        val viewModel = viewModel()

        updateRequired.value = UpdateRequired(minClient = 57)

        assertEquals(UpdateStage.ASKING_PLAY, viewModel.stage.value)
    }

    @Test
    fun `a build the mediator already refused when the screen opened asks Play at once`() {
        updateRequired.value = UpdateRequired(minClient = null)

        assertEquals(UpdateStage.ASKING_PLAY, viewModel().stage.value)
    }

    @Test
    fun `runs Play's immediate flow when Play offers one`() = runTest {
        play.offers = true
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)

        viewModel.startPlayFlow(launcher)

        assertEquals(UpdateStage.PLAY_RUNNING, viewModel.stage.value)
        assertEquals(listOf(launcher), play.launchers)
    }

    @Test
    fun `shows the blocking sheet when Play offers no update`() = runTest {
        play.offers = false
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)

        viewModel.startPlayFlow(launcher)

        assertEquals(UpdateStage.SHEET, viewModel.stage.value)
    }

    @Test
    fun `asks Play only while the stage is ASKING_PLAY`() = runTest {
        // Nothing refused: Google is not contacted
        val viewModel = viewModel()

        viewModel.startPlayFlow(launcher)

        assertEquals(emptyList<Any>(), play.launchers)
        assertEquals(0, play.asked)
        assertEquals(UpdateStage.IDLE, viewModel.stage.value)
    }

    @Test
    fun `a user who declines Play's flow, or a flow that fails, lands on the sheet`() = runTest {
        for (code in listOf(RESULT_CANCELED, RESULT_IN_APP_UPDATE_FAILED)) {
            play.offers = true
            val viewModel = viewModel()
            updateRequired.value = UpdateRequired(minClient = 57)
            viewModel.startPlayFlow(launcher)

            viewModel.onPlayResult(code)

            assertEquals("result $code", UpdateStage.SHEET, viewModel.stage.value)
            updateRequired.value = null
        }
    }

    @Test
    fun `an accepted update leaves the flow running, since Play restarts the app`() = runTest {
        play.offers = true
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)
        viewModel.startPlayFlow(launcher)

        viewModel.onPlayResult(RESULT_OK)

        assertEquals(UpdateStage.PLAY_RUNNING, viewModel.stage.value)
    }

    @Test
    fun `a flow left running behind the app is asked for again when the app returns`() = runTest {
        play.offers = true
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)
        viewModel.startPlayFlow(launcher)

        viewModel.onResumed()
        assertEquals(UpdateStage.ASKING_PLAY, viewModel.stage.value)
        viewModel.startPlayFlow(launcher)

        assertEquals(UpdateStage.PLAY_RUNNING, viewModel.stage.value)
        assertEquals(2, play.launchers.size)
    }

    @Test
    fun `a resume with no flow running changes nothing`() {
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)

        viewModel.onResumed()
        assertEquals(UpdateStage.ASKING_PLAY, viewModel.stage.value)
    }

    @Test
    fun `the sheet can be dismissed only to the read-only state, and it stays dismissed while the refusal holds`() = runTest {
        play.offers = false
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)
        viewModel.startPlayFlow(launcher)

        viewModel.onKeepReading()
        assertEquals(UpdateStage.READ_ONLY, viewModel.stage.value)

        // The same refusal, named again by the next NACK or a redial's session
        updateRequired.value = UpdateRequired(minClient = 58)
        viewModel.onResumed()
        assertEquals(UpdateStage.READ_ONLY, viewModel.stage.value)
    }

    @Test
    fun `dismissing does nothing outside the sheet`() {
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)

        viewModel.onKeepReading()

        assertEquals(UpdateStage.ASKING_PLAY, viewModel.stage.value)
    }

    @Test
    fun `every stage clears when the mediator takes the build again, and a later refusal starts over`() = runTest {
        play.offers = false
        val viewModel = viewModel()
        for (reach in listOf<() -> Unit>({}, { viewModel.onKeepReading() })) {
            updateRequired.value = UpdateRequired(minClient = 57)
            viewModel.startPlayFlow(launcher)
            reach()

            updateRequired.value = null

            assertEquals(UpdateStage.IDLE, viewModel.stage.value)
        }

        updateRequired.value = UpdateRequired(minClient = 60)
        assertEquals(UpdateStage.ASKING_PLAY, viewModel.stage.value)
    }

    @Test
    fun `a Play flow that was running clears with the refusal`() = runTest {
        play.offers = true
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)
        viewModel.startPlayFlow(launcher)

        updateRequired.value = null

        assertEquals(UpdateStage.IDLE, viewModel.stage.value)
    }

    @Test
    fun `an answer from Play that comes after the refusal cleared changes nothing`() = runTest {
        play.offers = true
        val viewModel = viewModel()
        updateRequired.value = UpdateRequired(minClient = 57)
        viewModel.startPlayFlow(launcher)
        updateRequired.value = null

        viewModel.onPlayResult(RESULT_CANCELED)

        assertEquals(UpdateStage.IDLE, viewModel.stage.value)
    }

    @Test
    fun `where Play may not be asked by itself the sheet shows at once and Play is not contacted`() = runTest {
        val cases = listOf(
            Triple("sideload", UpdateChannel.Sideload, false),
            Triple("another store", UpdateChannel.Store("org.fdroid.fdroid"), false),
            Triple("Play with Tor for all chats", UpdateChannel.Play, true),
        )
        cases.forEach { (name, installedFrom, tor) ->
            channel = installedFrom
            torForAll.value = tor
            updateRequired.value = UpdateRequired(minClient = 57)

            val viewModel = viewModel()

            assertEquals(name, UpdateStage.SHEET, viewModel.stage.value)
            assertEquals(name, 0, play.asked)
            updateRequired.value = null
        }
    }

    @Test
    fun `Update asks Play only for a Play install on Tor, and otherwise opens the link`() = runTest {
        play.offers = true
        val cases = listOf(
            Triple("Play, Tor off", UpdateChannel.Play to false, 0),
            Triple("Play, Tor on", UpdateChannel.Play to true, 1),
            Triple("sideload, Tor on", UpdateChannel.Sideload to true, 0),
            Triple("other store, Tor off", UpdateChannel.Store("org.fdroid.fdroid") to false, 0),
        )
        cases.forEach { (name, setup, asks) ->
            play.asked = 0
            channel = setup.first
            torForAll.value = setup.second
            updateRequired.value = UpdateRequired(minClient = 57)
            val viewModel = viewModel()
            var opened = 0

            viewModel.onUpdateTapped(launcher) { opened++ }

            assertEquals(name, asks, play.asked)
            assertEquals(name, 1 - asks, opened)
            updateRequired.value = null
        }
    }

    /** Play as the repository sees it: an offer or none, and what it was asked. */
    private class FakePlay : InAppUpdateRepository {
        var offers = false
        var asked = 0
        val launchers = mutableListOf<ActivityResultLauncher<IntentSenderRequest>>()

        override suspend fun startImmediateUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean {
            asked++
            if (offers) launchers += launcher
            return offers
        }
    }

    private companion object {
        const val RESULT_OK = -1
        const val RESULT_CANCELED = 0
        const val RESULT_IN_APP_UPDATE_FAILED = 1
    }
}
