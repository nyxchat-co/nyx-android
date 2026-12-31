package com.nyx.nyxchat.desktop

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.data.devices.PreferenceJoinMarker
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.OwnDevice
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.login.LogInViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A computer whose process ended while it joined an account, started again over the files it left, through the graph of the app. */
class JoinRestartTest {
    private val roots = mutableListOf<File>()

    @AfterTest
    fun tearDown() {
        roots.forEach { it.deleteRecursively() }
    }

    private suspend fun restartedAfter(stage: JoinStage?, setupComplete: Boolean): DesktopComponent {
        val root = Files.createTempDirectory("nyx-join").toFile().also { roots += it }
        val secrets = FakeDeviceSecretStore()
        val first = testComponent(root, secrets)
        first.pinProtector.protect(PIN)
        stage?.let { check(PreferenceJoinMarker(first.userPreferences).mark(it)) }
        if (stage != null && stage != JoinStage.CODE) first.devices.putOwnDevice(mainDevice)
        if (setupComplete) first.users.saveOnboardingProfile("Ana", null, biometricsEnabled = false)
        first.openFiles.closeAll()
        return testComponent(root, secrets)
    }

    private suspend fun DesktopComponent.joinPendingAfterPin(): Boolean {
        val viewModel = viewModelComponentFactory().create(SavedStateHandle()).viewModels.getValue(LogInViewModel::class.java).get() as LogInViewModel
        viewModel.loadUserData()
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.showPinInput } }
        PIN.indices.forEach { viewModel.onPinChange(PIN.take(it + 1)) }
        return withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.loginSuccess } }.joinPending
    }

    @Test
    fun `a join that was cut off opens the PIN and leads back to the join, with the account filed or not`() = runBlocking {
        for (stage in listOf(JoinStage.PAIRED, JoinStage.FILED)) {
            val restarted = restartedAfter(stage, setupComplete = false)

            assertEquals(Destinations.LOGIN, restarted.openingRoute())
            assertEquals(JoinStep.STARTING_OVER, restarted.joinProgress.step.value)
            assertEquals(true, restarted.joinPendingAfterPin(), "$stage")
        }
    }

    @Test
    fun `a mark on a computer whose account is complete is taken off by its PIN, which opens the chats`() = runBlocking {
        for (stage in listOf(JoinStage.PAIRED, JoinStage.FILED)) {
            val restarted = restartedAfter(stage, setupComplete = true)

            assertEquals(Destinations.LOGIN, restarted.openingRoute())
            assertEquals(false, restarted.joinPendingAfterPin(), "$stage")
            assertEquals(null, PreferenceJoinMarker(restarted.userPreferences).stage())
            assertEquals(JoinStep.DONE, restarted.joinProgress.step.value)
        }
    }

    @Test
    fun `a code nobody scanned opens Welcome, and a linked computer its chats`() = runBlocking {
        assertEquals(Destinations.WELCOME, restartedAfter(JoinStage.CODE, setupComplete = false).openingRoute())

        val linked = restartedAfter(stage = null, setupComplete = true)
        assertEquals(Destinations.LOGIN, linked.openingRoute())
        assertEquals(JoinStep.IDLE, linked.joinProgress.step.value)
        assertEquals(false, linked.joinPendingAfterPin())
    }

    private companion object {
        val mainDevice = OwnDevice("d1", "Phone", "android", main = true, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:main")
        const val PIN = "123456"
        const val TIMEOUT_MS = 30_000L
    }
}
