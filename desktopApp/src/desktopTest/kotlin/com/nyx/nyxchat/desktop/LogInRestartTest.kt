package com.nyx.nyxchat.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.login.LogInViewModel
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** A linked desktop that is started again: the vault and the setup it left decide the route, and the PIN unlocks through the same rules as on a phone. */
class LogInRestartTest {
    private val root: File = Files.createTempDirectory("nyx-restart").toFile()
    private val secrets = FakeDeviceSecretStore()

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private suspend fun linkedAccount() {
        val linked = testComponent(root, secrets)
        linked.pinProtector.protect(PIN)
        linked.users.saveOnboardingProfile("Ana", null, biometricsEnabled = false)
        linked.openFiles.closeAll()
    }

    private fun logIn(component: DesktopComponent): LogInViewModel =
        component.viewModelComponentFactory().create(SavedStateHandle()).viewModels.getValue(LogInViewModel::class.java).get() as LogInViewModel

    @Test
    fun `a new start of a linked desktop opens on the PIN, a fresh one on Welcome`() = runBlocking {
        assertEquals(Destinations.WELCOME, testComponent(root, secrets).openingRoute())

        linkedAccount()

        assertEquals(Destinations.LOGIN, testComponent(root, secrets).openingRoute())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the unlock screen of a linked desktop shows the PIN pad`() {
        runBlocking { linkedAccount() }
        val restarted = testComponent(root, secrets)

        runComposeUiTest {
            setContent { DesktopRoot(restarted, Destinations.LOGIN) }

            waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodesWithText("Enter your passcode to log in.").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a locked window draws nothing past the PIN`() {
        runBlocking { linkedAccount() }
        val restarted = testComponent(root, secrets)
        runBlocking { unlock(restarted) }

        runComposeUiTest {
            setContent { DesktopRoot(restarted, Destinations.HOME) }
            waitForIdle()
            // The pane's navigation takes the main thread alone, and resumes on the one that asks for it
            runOnUiThread { restarted.navigationHandler.navigate(Destinations.LICENCES) }
            waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodesWithText("Licences").fetchSemanticsNodes().isNotEmpty() }

            runOnIdle { assertTrue(restarted.authState.onLocked()) }

            waitUntil(timeoutMillis = TIMEOUT_MS) { onAllNodesWithText("Licences").fetchSemanticsNodes().isEmpty() }
        }
    }

    private suspend fun unlock(restarted: DesktopComponent) {
        restarted.openingRoute()
        val viewModel = logIn(restarted)
        viewModel.loadUserData()
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.showPinInput } }
        PIN.forEachIndexed { index, _ -> viewModel.onPinChange(PIN.take(index + 1)) }
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.loginSuccess } }
    }

    @Test
    fun `after a restart the PIN unlocks to Home and the session is open`() = runBlocking {
        linkedAccount()
        val restarted = testComponent(root, secrets)
        restarted.openingRoute()
        val viewModel = logIn(restarted)
        viewModel.loadUserData()
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.showPinInput } }

        PIN.forEachIndexed { index, _ -> viewModel.onPinChange(PIN.take(index + 1)) }

        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.loginSuccess } }
        assertTrue(restarted.keyGate.isOpen)
    }

    @Test
    fun `a wrong PIN is counted and keeps the keys closed`() = runBlocking {
        linkedAccount()
        val restarted = testComponent(root, secrets)
        restarted.openingRoute()
        val viewModel = logIn(restarted)
        viewModel.loadUserData()
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.showPinInput } }

        WRONG_PIN.forEachIndexed { index, _ -> viewModel.onPinChange(WRONG_PIN.take(index + 1)) }

        val state = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shouldResetPin } }
        assertTrue((AppConstants.Security.MAX_PIN_ATTEMPTS - 1).toString() in state.errorMessage, state.errorMessage)
        assertFalse(state.loginSuccess)
        assertFalse(restarted.keyGate.isOpen)
    }

    @Test
    fun `after a restart the duress PIN destroys the device key and the vault`() = runBlocking {
        linkedAccount()
        val restarted = testComponent(root, secrets)
        val vault = restarted.pinProtector as KeyVault
        vault.setDuressPin(PIN, DURESS_PIN)

        assertEquals(KeyVault.Unlock.Duress, vault.unlockWithPin(DURESS_PIN))

        assertFalse(secrets.holdsSecret)
        assertFalse(File(root, KeyVault.FILE_NAME).exists())
    }

    private companion object {
        const val PIN = "123456"
        const val WRONG_PIN = "654321"
        const val DURESS_PIN = "246810"
        const val TIMEOUT_MS = 30_000L
    }
}
