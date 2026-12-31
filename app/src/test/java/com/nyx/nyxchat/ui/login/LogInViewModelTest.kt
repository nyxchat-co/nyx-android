package com.nyx.nyxchat.ui.login

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.BiometricNotNowException
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.ChatsUnreadableException
import com.nyx.nyxchat.domain.auth.DatabaseLock
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.auth.model.PinAttemptInfo
import com.nyx.nyxchat.domain.auth.usecase.ClearExpiredLockoutUseCase
import com.nyx.nyxchat.domain.auth.usecase.EnrollBiometricWrapUseCase
import com.nyx.nyxchat.domain.auth.usecase.GetPinAttemptInfoUseCase
import com.nyx.nyxchat.domain.auth.usecase.HasBiometricBlockUseCase
import com.nyx.nyxchat.domain.auth.usecase.PinBeforeBiometricUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricEnrolCipherUseCase
import com.nyx.nyxchat.domain.auth.usecase.PrepareBiometricUnlockUseCase
import com.nyx.nyxchat.domain.auth.usecase.RemoveBiometricBlockUseCase
import com.nyx.nyxchat.domain.auth.usecase.ScheduleBiometricRekeyUseCase
import com.nyx.nyxchat.domain.auth.usecase.UnlockWithBiometricUseCase
import com.nyx.nyxchat.domain.auth.usecase.ValidatePinUseCase
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.devices.MemoryJoinMarker
import com.nyx.nyxchat.domain.model.LockScreenProfile
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.notification.usecase.ClearIncomingNotificationsUseCase
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.onboarding.usecase.RepairSetupFlagUseCase
import com.nyx.nyxchat.domain.push.usecase.RemovePushRegistrationUseCase
import com.nyx.nyxchat.domain.security.DeviceLockState
import com.nyx.nyxchat.domain.security.usecase.SetBiometricsEnabledUseCase
import com.nyx.nyxchat.domain.usecase.navia.NaviaInitializer
import com.nyx.nyxchat.domain.user.usecase.GetLockScreenProfileUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.testKeys
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import javax.crypto.Cipher
import javax.inject.Provider

/**
 * The login screen's hand-off to HOME: `loginSuccess`, which navigates there, turns true only once
 * [AuthenticationStateManager.onLoginSuccess] has opened the session, for a PIN and for
 * biometrics alike. A start held up by the close of a lock (`docs/protocols/push.md`, "What a woken app does") holds up
 * `loginSuccess` with it, so HOME never shows with `isAuthenticated` false or the key gate closed.
 *
 * The manager is the real one, its collaborators mocked at their boundaries, so the hold-up is the
 * manager's own: a lock whose close is still closing Navia keeps the session start waiting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogInViewModelTest {
    private companion object {
        val PIN = "1".repeat(AppConstants.Security.PIN_LENGTH)
        const val INVALIDATED_NOTICE = "Your biometrics changed."
        const val FAILED_NOTICE = "Fingerprint didn't work."
    }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val validatePinUseCase: ValidatePinUseCase = mock()
    private val getPinAttemptInfoUseCase: GetPinAttemptInfoUseCase = mock()
    private val errorHandler: ErrorHandler = mock()
    private val recoverInterruptedRestore: com.nyx.nyxchat.domain.backup.RecoverInterruptedRestoreUseCase = mock()
    private val setBiometricsEnabled: SetBiometricsEnabledUseCase = mock()
    private val context: Context = mock()

    /** Texts by resource id, so a test reads what the view model put on the screen without a resource table. */
    private val strings = object : AppLanguageStrings(context) {
        override fun getString(id: Int): String = when (id) {
            R.string.login_biometric_invalidated_notice -> INVALIDATED_NOTICE
            R.string.login_biometric_failed_notice -> FAILED_NOTICE
            else -> "string:$id"
        }

        override fun getString(id: Int, vararg args: Any): String = "string:$id:${args.joinToString(",")}"

        override fun getQuantityString(id: Int, quantity: Int): String = "plural:$id:$quantity"
    }
    private val repairSetupFlag: RepairSetupFlagUseCase = mock()
    private val joinMarker = MemoryJoinMarker()
    private val join: JoinAccountUseCase = mock()

    private val naviaInitializer: NaviaInitializer = mock()
    private val disconnectWebSocketUseCase: DisconnectWebSocketUseCase = mock()
    private val requestNotificationPermission: RequestNotificationPermissionUseCase = mock()
    private val keyGate = KeyGate()
    private val databaseLock: DatabaseLock = mock()
    private val vault = FakeBiometricVault(keyGate)
    private val phone = FakePhoneLock()
    private val pinPads = PinPads()
    private val manager = AuthenticationStateManager(
        naviaInitializer = naviaInitializer,
        disconnectWebSocketUseCase = Provider { disconnectWebSocketUseCase },
        removePushRegistration = Provider { mock<RemovePushRegistrationUseCase>() },
        requestNotificationPermission = requestNotificationPermission,
        clearIncomingNotifications = mock<ClearIncomingNotificationsUseCase>(),
        engagedCallHook = NoEngagedCallHook(),
        appLockCleanups = Provider { emptySet() },
        attachmentTransfers = Provider { mock<AttachmentTransferRepository>() },
        keyGate = keyGate,
        databaseLock = databaseLock,
        workHold = BackupWorkHold(),
        stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository(),
        chooseInitialLevel = Provider { com.nyx.nyxchat.domain.tor.chosenLevel() },
        webSocketInitializer = { mock() },
    )

    /** Completes once the lock's close has closed Navia. */
    private val naviaClosing = CompletableDeferred<Unit>()

    @Before
    fun setUp() = runTest {
        whenever(getPinAttemptInfoUseCase()).thenReturn(flowOf(PinAttemptInfo()))
        // A right PIN opens the vault, which loads the keys into the gate
        whenever(validatePinUseCase.invoke(any())).thenAnswer {
            keyGate.load(testKeys())
            ValidatePinUseCase.Result.Success
        }
        whenever(setBiometricsEnabled.invoke(any())).thenReturn(SetBiometricsEnabledUseCase.Result.Success)
        whenever(disconnectWebSocketUseCase.invoke()).thenReturn(Result.Success(Unit))
        whenever(requestNotificationPermission.invoke(any())).thenReturn(RequestNotificationPermissionUseCase.Result.NotNeeded)
        whenever(naviaInitializer.initializeForAuthenticatedUser()).thenReturn(true)
        naviaInitializer.stub {
            onBlocking { cleanupOnLogout() } doSuspendableAnswer { naviaClosing.await() }
        }
    }

    @Test
    fun `chats this build cannot read ask for an update, with no session and the gate closed`() = runTest {
        whenever(databaseLock.openForSession(any())).thenThrow(ChatsUnreadableException(IllegalStateException()))
        val viewModel = viewModel()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.chatsUnreadable)
        assertFalse(viewModel.uiState.value.loginSuccess)
        assertFalse(manager.isAuthenticated.value)
        assertFalse(keyGate.isOpen)

        viewModel.onChatsUnreadableDismissed()
        assertFalse(viewModel.uiState.value.chatsUnreadable)
    }

    @Test
    fun `damaged chats are named at the PIN that finds them, and a dismissed notice does not stop the next PIN`() = runTest {
        whenever(databaseLock.openForSession(any())).thenThrow(ChatsDamagedException(IllegalStateException())).thenReturn(Unit)
        val viewModel = viewModel()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.chatsDamaged)
        assertFalse(viewModel.uiState.value.chatsUnreadable)
        assertFalse(manager.isAuthenticated.value)
        assertFalse(keyGate.isOpen)

        viewModel.onChatsDamagedDismissed()
        assertFalse(viewModel.uiState.value.chatsDamaged)
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `chats found damaged while the login finishes keep it from HOME, and the next login screen says why`() = runTest {
        whenever(databaseLock.openForSession(any())).thenAnswer { it.getArgument<() -> Unit>(0)() }
        val viewModel = viewModel()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.loginSuccess)
        assertTrue(viewModel.uiState.value.chatsDamaged)

        val afterTheLock = viewModel(getLockScreenProfileUseCase = profileWithBiometrics(enabled = true))
        afterTheLock.loadUserData()
        advanceUntilIdle()
        assertTrue(afterTheLock.uiState.value.chatsDamaged)
        assertFalse(afterTheLock.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `should report loginSuccess only once the session is open when the PIN is accepted while a lock's close is still running`() = runTest {
        // Given - a session that locked, its close still closing Navia
        lockWithTheCloseRunning()
        val viewModel = viewModel()
        val authenticatedAtLoginSuccess = recordAuthenticatedAtLoginSuccess(viewModel)
        runCurrent()

        // When - the PIN is accepted
        viewModel.onPinChange(PIN)
        runCurrent()

        // Then - no HOME, and the PIN is not checked until the close is done: the unlock loads the
        // keys, which the close would zero
        verifyNoInteractions(validatePinUseCase)
        assertFalse(viewModel.uiState.value.loginSuccess)

        // When the close has closed Navia
        naviaClosing.complete(Unit)
        advanceUntilIdle()
        verify(validatePinUseCase).invoke(ValidatePinUseCase.Params(PIN))

        // Then - HOME, with the session and the key gate open by the time it was asked for
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertTrue(manager.isAuthenticated.value)
        assertFalse(manager.isLocked.value)
        assertEquals(listOf(true to true), authenticatedAtLoginSuccess)
        verifyNoInteractions(errorHandler)
    }

    @Test
    fun `should report loginSuccess only once the session is open when biometrics pass while a lock's close is still running`() = runTest {
        // Given - a session that locked, its close still closing Navia, and the biometric prompt up
        lockWithTheCloseRunning()
        val viewModel = viewModel()
        val authenticatedAtLoginSuccess = recordAuthenticatedAtLoginSuccess(viewModel)
        viewModel.requestBiometricAuthentication()
        runCurrent()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)

        // When - biometrics pass
        viewModel.onBiometricSuccess(vault.cipher)
        runCurrent()

        // Then - the prompt is gone at once, and no HOME while the start waits for the close
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertFalse(viewModel.uiState.value.loginSuccess)

        // When the close has closed Navia
        naviaClosing.complete(Unit)
        advanceUntilIdle()

        // Then - HOME, with the session and the key gate open by the time it was asked for
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertTrue(manager.isAuthenticated.value)
        assertFalse(manager.isLocked.value)
        assertEquals(listOf(true to true), authenticatedAtLoginSuccess)
        verifyNoInteractions(errorHandler)
    }

    @Test
    fun `should recover an interrupted restore after the PIN opened the session, before HOME`() = runTest {
        manager.setSetupCompletedState(true)
        val viewModel = viewModel()
        runCurrent()
        var authenticatedWhenRecovering: Boolean? = null
        whenever(recoverInterruptedRestore.invoke()).doSuspendableAnswer {
            authenticatedWhenRecovering = manager.isAuthenticated.value
            Unit
        }

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        verify(recoverInterruptedRestore).invoke()
        assertEquals("the gate is open when it runs", true, authenticatedWhenRecovering)
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `should recover an interrupted restore after a biometric unlock too`() = runTest {
        manager.setSetupCompletedState(true)
        val viewModel = viewModel()
        viewModel.requestBiometricAuthentication()
        runCurrent()

        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        verify(recoverInterruptedRestore).invoke()
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `should keep the typed digits for a rotated screen, and drop them once a check starts`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange("1234")
        // A screen recreated by a rotation reads the digits back from here
        assertEquals("1234", viewModel.typedPin)
        // What the state carries stays the length
        assertEquals(4, viewModel.uiState.value.pinLength)

        whenever(validatePinUseCase.invoke(ValidatePinUseCase.Params("123456"))).thenReturn(ValidatePinUseCase.Result.Success)
        viewModel.onPinChange("123456")
        advanceUntilIdle()

        assertEquals("", viewModel.typedPin)
    }

    @Test
    fun `should empty the typed digits at the six-digit auto-submit`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)

        viewModel.onPinChange("12345")
        assertEquals("12345", viewModel.typedPin)
        viewModel.onPinChange("123456")

        assertEquals("", viewModel.typedPin)
    }

    @Test
    fun `should hold no typed digits after a wrong PIN and the pad reset`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)

        viewModel.onPinChange("123456")
        advanceUntilIdle()
        assertEquals("", viewModel.typedPin)

        // A digit typed on the emptied pad is the first of the next try
        viewModel.onPinChange("9")
        viewModel.onPinResetHandled()
        assertEquals("", viewModel.typedPin)
    }

    @Test
    fun `should check the six digit PIN once while its check runs`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        val answer = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { answer.await() }

        viewModel.onPinChange("123456")
        viewModel.onPinChange("123456")
        runCurrent()

        verify(validatePinUseCase, times(1)).invoke(any())
        answer.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    @Test
    fun `should not offer the prompt again while a PIN check is running`() = runTest {
        // Given - the prompt was dismissed, and a PIN check waits
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onBiometricCancelled()
        val answer = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { answer.await() }
        viewModel.onPinChange("123456")
        runCurrent()

        // When - the user leaves the app and comes back
        viewModel.rearmBiometricPrompt()
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
        answer.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    @Test
    fun `should not offer the fingerprint while the PIN is locked out, and offer it again once the lockout ends`() = runTest {
        // Given - a phone that is locked out when the screen loads
        val info = MutableStateFlow(PinAttemptInfo(isLockedOut = true, remainingLockoutSeconds = 30, remainingAttempts = 0))
        whenever(getPinAttemptInfoUseCase()).thenReturn(info)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        runCurrent()

        // When - the screen loads and the user taps the fingerprint button
        viewModel.loadUserData()
        runCurrent()
        viewModel.requestBiometricAuthentication()
        runCurrent()

        // Then - no prompt, and the vault was not asked for a cipher
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(0, vault.prepareUnlockCalls)

        // Then - the PIN pad, which has no fingerprint button
        assertTrue(viewModel.uiState.value.showPinInput)

        // When - the lockout ends, without the user leaving the app
        info.value = PinAttemptInfo()
        advanceUntilIdle()

        // Then - the fingerprint screen is back with a cipher ready, and the prompt waits for the button
        assertFalse(viewModel.uiState.value.showPinInput)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
    }

    // the one quiet second try after a refusal that can pass

    @Test
    fun `a refused fingerprint is tried once more by itself, and the prompt opens`() = runTest {
        val viewModel = refusedAtLoad()

        vault.prepared = null
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        assertFalse(viewModel.uiState.value.showPinInput)
        assertEquals(2, vault.prepareUnlockCalls)
    }

    @Test
    fun `the second try happens once, and leaves the pad with the key and no word`() = runTest {
        val viewModel = refusedAtLoad()

        advanceUntilIdle()

        assertEquals(2, vault.prepareUnlockCalls)
        assertTrue(viewModel.uiState.value.showPinInput)
        assertTrue(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showError)
    }

    @Test
    fun `the second try waits until the phone says it is unlocked`() = runTest {
        phone.locked.value = true
        val viewModel = refusedAtLoad()
        advanceUntilIdle()
        assertEquals(1, vault.prepareUnlockCalls)

        vault.prepared = null
        phone.locked.value = false
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(0, phone.locked.subscriptionCount.value)
    }

    @Test
    fun `a PIN typed before the second try keeps its digits, and no prompt comes`() = runTest {
        val viewModel = refusedAtLoad()

        viewModel.onPinChange("12")
        vault.prepared = null
        advanceUntilIdle()

        assertNoSecondTry(viewModel)
        assertEquals("12", viewModel.typedPin)
    }

    @Test
    fun `a PIN typed while the second try makes its cipher keeps its digits, and no prompt comes`() = runTest {
        val viewModel = refusedAtLoad()
        vault.prepared = null
        vault.held = CompletableDeferred()
        advanceUntilIdle()
        assertEquals(2, vault.prepareUnlockCalls)

        viewModel.onPinChange("12")
        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.showPinInput)
        assertEquals("12", viewModel.typedPin)
    }

    @Test
    fun `the second try is dropped when the pad goes`() = runTest {
        val viewModel = refusedAtLoad()

        viewModel.forgetTypedPin()
        vault.prepared = null
        advanceUntilIdle()

        assertNoSecondTry(viewModel)
    }

    @Test
    fun `the second try is dropped as the app is left, and the return has one of its own`() = runTest {
        val viewModel = refusedAtLoad()

        viewModel.rearmBiometricPrompt()
        advanceUntilIdle()
        assertEquals(1, vault.prepareUnlockCalls)

        viewModel.loadUserData()
        advanceUntilIdle()
        assertEquals(3, vault.prepareUnlockCalls)
    }

    @Test
    fun `the second try asks the vault nothing while a lockout runs`() = runTest {
        val info = MutableStateFlow(PinAttemptInfo())
        whenever(getPinAttemptInfoUseCase()).thenReturn(info)
        val viewModel = refusedAtLoad()

        info.value = PinAttemptInfo(isLockedOut = true, remainingLockoutSeconds = 30, remainingAttempts = 0)
        runCurrent()
        vault.prepared = null
        advanceTimeBy(10_000)

        assertNoSecondTry(viewModel)
        // The countdown ends with the lockout, or the test would wait for it for good
        info.value = PinAttemptInfo()
        advanceUntilIdle()
    }

    @Test
    fun `a fingerprint that opened meanwhile raises no second prompt once it is dismissed`() = runTest {
        val viewModel = refusedAtLoad()
        vault.prepared = null
        viewModel.loadUserData()
        runCurrent()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)

        viewModel.onBiometricCancelled()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(2, vault.prepareUnlockCalls)
    }

    @Test
    fun `a tap before the second try takes its place, and says why when refused`() = runTest {
        val viewModel = refusedAtLoad()

        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertEquals(2, vault.prepareUnlockCalls)
        assertEquals("string:${R.string.login_unlock_phone_first}", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `a tap while the second try makes its cipher is answered by it, with words when refused`() = runTest {
        val viewModel = refusedAtLoad()
        vault.held = CompletableDeferred()
        advanceUntilIdle()

        viewModel.requestBiometricAuthentication()
        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, vault.prepareUnlockCalls)
        assertEquals("string:${R.string.login_unlock_phone_first}", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `the call's pad drops the second try as the phone locks`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        viewModel.loadUserData(onCallPad = true)
        runCurrent()

        phone.locked.value = true
        vault.prepared = null
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
    }

    @Test
    fun `a reload opens no prompt over digits already typed`() = runTest {
        val viewModel = refusedAtLoad()
        viewModel.onPinChange("12")

        vault.prepared = null
        viewModel.loadUserData()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.showPinInput)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals("12", viewModel.typedPin)
    }

    @Test
    fun `a tap on the fingerprint over typed digits opens the prompt and lets the digits go`() = runTest {
        val viewModel = refusedAtLoad()
        viewModel.onPinChange("12")
        vault.prepared = null

        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        assertEquals("", viewModel.typedPin)
    }

    @Test
    fun `a tap's cipher that comes while the PIN is checked raises no prompt`() = runTest {
        val check = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { check.await() }
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.held = CompletableDeferred()
        viewModel.requestBiometricAuthentication()
        runCurrent()

        viewModel.onPinChange(PIN)
        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        check.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    @Test
    fun `a tap's cipher that comes while a PIN waits for the phone's own raises no prompt`() = runTest {
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED))
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.held = CompletableDeferred()
        viewModel.requestBiometricAuthentication()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.phoneUnlockDue)

        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a tap's cipher that comes after the PIN opened Nyx raises no prompt`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.held = CompletableDeferred()
        viewModel.requestBiometricAuthentication()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)

        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a refusal that comes after the PIN opened Nyx brings no second try`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.held = CompletableDeferred()
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        viewModel.loadUserData(onCallPad = true)
        runCurrent()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)

        vault.held?.complete(Unit)
        runCurrent()
        vault.prepared = null
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
    }

    @Test
    fun `the prompt that follows an expired one stays off a PIN being checked`() = runTest {
        val check = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { check.await() }
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()
        vault.unlockResult = BiometricVault.UnlockResult.EXPIRED
        val opening = CompletableDeferred<Unit>()
        vault.held = opening
        viewModel.onBiometricSuccess(vault.cipher)
        runCurrent()
        val nextCipher = CompletableDeferred<Unit>()
        vault.held = nextCipher
        opening.complete(Unit)
        runCurrent()

        viewModel.onPinChange(PIN)
        runCurrent()
        nextCipher.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, vault.prepareUnlockCalls)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertFalse(viewModel.uiState.value.biometricRetry)
        check.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    @Test
    fun `a dismissed prompt of the second try does not open again as the screen loads again`() = runTest {
        val viewModel = refusedAtLoad()
        vault.prepared = null
        advanceUntilIdle()
        viewModel.onBiometricCancelled()

        viewModel.loadUserData()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a dismissed prompt of the second try does not open again as the call pad's phone locks and unlocks`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        viewModel.loadUserData(onCallPad = true)
        runCurrent()
        vault.prepared = null
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        viewModel.onBiometricCancelled()

        phone.locked.value = true
        advanceUntilIdle()
        phone.locked.value = false
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `the call's pad has a second try again after the phone was locked`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()
        assertEquals(2, vault.prepareUnlockCalls)

        phone.locked.value = true
        advanceUntilIdle()
        phone.locked.value = false
        advanceUntilIdle()

        assertEquals(4, vault.prepareUnlockCalls)
    }

    @Test
    fun `an invalidated key is put away whole, whatever drops the second try that found it`() = runTest {
        val turningOff = CompletableDeferred<Unit>()
        whenever(setBiometricsEnabled.invoke(any())).doSuspendableAnswer {
            turningOff.await()
            SetBiometricsEnabledUseCase.Result.Success
        }
        val viewModel = refusedAtLoad()
        vault.prepared = BiometricVault.UnlockCipher.Invalidated
        advanceUntilIdle()

        viewModel.onPinChange("1")
        turningOff.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, vault.removed)
        assertFalse(viewModel.uiState.value.offersFingerprint)
        assertEquals(INVALIDATED_NOTICE, viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `a key that has to be made again is not offered, on this screen or as it loads again`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        vault.unlockResult = BiometricVault.UnlockResult.NOT_AUTHENTICATED
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.offersFingerprint)

        viewModel.rearmBiometricPrompt()
        viewModel.loadUserData()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
    }

    /** A login screen whose first cipher the Keystore refused, with the second try still to come. */
    private suspend fun TestScope.refusedAtLoad(): LogInViewModel = viewModel(profileWithBiometrics(enabled = true)).also {
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        it.loadUserData()
        runCurrent()
    }

    private fun assertNoSecondTry(viewModel: LogInViewModel) {
        assertEquals(1, vault.prepareUnlockCalls)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.showPinInput)
    }

    // the login screen's pad and a call's, alive at once

    @Test
    fun `only the pad in front raises a prompt nobody tapped for`() = runTest {
        val login = refusedAtLoad()
        val call = callPad()

        vault.prepared = null
        advanceUntilIdle()

        assertFalse(login.uiState.value.showBiometricPrompt)
        assertTrue(call.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a pad that comes back to the front takes the prompt with it`() = runTest {
        val login = refusedAtLoad()
        val call = callPad()
        login.onPadInFront()

        vault.prepared = null
        advanceUntilIdle()

        assertTrue(login.uiState.value.showBiometricPrompt)
        assertFalse(call.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a pad that goes gives the front back`() = runTest {
        val login = refusedAtLoad()
        val call = callPad()
        call.forgetTypedPin()

        vault.prepared = null
        advanceUntilIdle()

        assertTrue(login.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `no prompt by itself over digits typed on the other pad`() = runTest {
        val call = callPad()
        call.onBiometricCancelled()
        call.onPinChange("12")

        val login = viewModel(profileWithBiometrics(enabled = true))
        login.loadUserData()
        advanceUntilIdle()

        assertFalse(login.uiState.value.showBiometricPrompt)
        assertTrue(login.uiState.value.offersFingerprint)
    }

    @Test
    fun `no prompt by itself while the other pad's PIN is checked`() = runTest {
        val check = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { check.await() }
        val call = viewModel()
        call.loadUserData(onCallPad = true)
        call.onPinChange(PIN)
        runCurrent()

        val login = viewModel(profileWithBiometrics(enabled = true))
        login.loadUserData()
        runCurrent()

        assertFalse(login.uiState.value.showBiometricPrompt)
        check.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    @Test
    fun `no prompt by itself while the other pad's fingerprint opens the session`() = runTest {
        val call = callPad()
        val opening = CompletableDeferred<Unit>()
        vault.held = opening
        call.onBiometricSuccess(vault.cipher)
        runCurrent()
        vault.held = null

        val login = viewModel(profileWithBiometrics(enabled = true))
        login.loadUserData()
        runCurrent()

        assertFalse(login.uiState.value.showBiometricPrompt)
        opening.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `no prompt by itself over an open session, where a tap still gets one`() = runTest {
        val login = refusedAtLoad()
        manager.setSetupCompletedState(true)
        keyGate.load(testKeys())
        manager.onLoginSuccess()

        vault.prepared = null
        advanceUntilIdle()
        assertFalse(login.uiState.value.showBiometricPrompt)

        login.requestBiometricAuthentication()
        advanceUntilIdle()
        assertTrue(login.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `no prompt by itself over a modal`() = runTest {
        whenever(databaseLock.openForSession(any())).thenThrow(ChatsUnreadableException(IllegalStateException()))
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.chatsUnreadable)

        viewModel.loadUserData()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
    }

    private suspend fun TestScope.callPad(): LogInViewModel = viewModel(profileWithBiometrics(enabled = true)).also {
        it.loadUserData(onCallPad = true)
        runCurrent()
    }

    // the PIN before the fingerprint

    @Test
    fun `should show the PIN pad and no prompt while the PIN comes first, and count the PIN unlock`() = runTest {
        vault.pinFirst = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))

        viewModel.loadUserData()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.pinFirst)
        assertTrue(state.showPinInput)
        assertFalse(state.isLoading)
        assertFalse(state.showBiometricPrompt)
        assertEquals(0, vault.prepareUnlockCalls)

        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertEquals(1, vault.pinFirstUnlocks)
    }

    @Test
    fun `should open with the fingerprint key of the pad while the PIN comes first`() = runTest {
        vault.pinFirst = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showBiometricPrompt)

        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)

        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertEquals(0, vault.pinFirstUnlocks)
    }

    @Test
    fun `should open the prompt by itself again at the return after the PIN no longer comes first`() = runTest {
        vault.pinFirst = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // A rotation reloads and keeps the pad
        viewModel.loadUserData()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pinFirst && viewModel.uiState.value.showPinInput)

        vault.pinFirst = false
        viewModel.rearmBiometricPrompt()
        viewModel.loadUserData()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.pinFirst)
        assertFalse(viewModel.uiState.value.showPinInput)
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `should say nothing about the PIN coming first without a fingerprint login`() = runTest {
        vault.pinFirst = true
        val viewModel = viewModel(profileWithBiometrics(enabled = false))

        viewModel.loadUserData()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.pinFirst)
        assertEquals(0, vault.pinFirstUnlocks)
    }

    @Test
    fun `should drop the line about the PIN when the fingerprint key finds the biometrics gone`() = runTest {
        vault.pinFirst = true
        vault.prepared = BiometricVault.UnlockCipher.Invalidated
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.pinFirst)
        assertEquals(INVALIDATED_NOTICE, viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `should not open the prompt while a PIN is being checked`() = runTest {
        vault.pinFirst = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        val answer = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { answer.await() }
        viewModel.onPinChange(PIN)
        runCurrent()

        viewModel.requestBiometricAuthentication()
        runCurrent()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        answer.complete(ValidatePinUseCase.Result.InvalidPin)
        advanceUntilIdle()
    }

    // errors on the PIN pad

    @Test
    fun `should show the attempts left in the language's plural, not as English text in the view model`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)
        whenever(getPinAttemptInfoUseCase()).thenReturn(flowOf(PinAttemptInfo(remainingAttempts = 3)))

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.showError)
        assertEquals("plural:${R.plurals.login_pin_attempts_remaining}:3", state.errorMessage)
        assertTrue(state.shouldResetPin)
    }

    @Test
    fun `should show the lockout line from a string resource`() = runTest {
        // The observer and the countdown's first tick see 30 seconds; the next tick sees it run out,
        // which ends the countdown (it would tick for as long as the lockout lasts otherwise)
        val locked = PinAttemptInfo(isLockedOut = true, remainingLockoutSeconds = 30L, remainingAttempts = 0)
        val expiring = PinAttemptInfo(isLockedOut = true, remainingLockoutSeconds = 1L, remainingAttempts = 0)
        whenever(getPinAttemptInfoUseCase()).thenReturn(flowOf(locked), flowOf(locked), flowOf(expiring))
        val viewModel = viewModel(profileWithBiometrics(enabled = false))

        runCurrent()

        assertEquals(
            "string:${R.string.login_lockout_message}:plural:${R.plurals.lockout_seconds}:30",
            viewModel.uiState.value.lockoutMessage,
        )
        assertEquals(30L, viewModel.uiState.value.lockoutSeconds)
    }

    @Test
    fun `should say that the PIN could not be checked and clear the pad when the Keystore fails the check`() = runTest {
        // Given a check that cannot run: the Keystore or the storage under it failed
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.VALIDATION_ERROR))

        // When
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // Then the pad shows the error, which is no wrong PIN, and empties itself
        val state = viewModel.uiState.value
        assertTrue(state.showError)
        assertEquals("string:${R.string.login_pin_check_failed}", state.errorMessage)
        assertEquals(0, state.pinLength)
        assertTrue("The typed PIN was left on the pad", state.shouldResetPin)
        assertFalse(state.loginSuccess)
    }

    @Test
    fun `a PIN the Keystore could not check is checked again once the phone's own PIN passed, and asks for that once`() = runTest {
        val unlockNeeded = ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED)
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        var refusals = 1
        whenever(validatePinUseCase.invoke(any())).thenAnswer {
            if (refusals-- > 0) return@thenAnswer unlockNeeded
            keyGate.load(testKeys())
            ValidatePinUseCase.Result.Success
        }

        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.phoneUnlockDue)
        assertEquals("string:${R.string.login_unlock_phone_first}", viewModel.uiState.value.errorMessage)

        viewModel.onPhoneUnlockAnswered(unlocked = false)
        viewModel.onPhoneUnlockAnswered(unlocked = true)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.phoneUnlockDue)
        verify(validatePinUseCase, times(1)).invoke(any())

        refusals = 2
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        viewModel.onPhoneUnlockAnswered(unlocked = true)
        advanceUntilIdle()
        assertFalse("still refused after the phone's PIN: the pad says so and asks no more", viewModel.uiState.value.phoneUnlockDue)
        assertFalse(viewModel.uiState.value.loginSuccess)

        refusals = 1
        viewModel.onPinChange(PIN)
        advanceUntilIdle()
        viewModel.onPhoneUnlockAnswered(unlocked = true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `a PIN whose check ends after its pad is gone is not held for the phone's unlock`() = runTest {
        val check = CompletableDeferred<ValidatePinUseCase.Result>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { check.await() }
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.onPinChange(PIN)
        runCurrent()

        viewModel.forgetTypedPin()
        check.complete(ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.phoneUnlockDue)
        viewModel.onPhoneUnlockAnswered(unlocked = true)
        advanceUntilIdle()
        verify(validatePinUseCase, times(1)).invoke(any())
    }

    @Test
    fun `a pad that does not enrol goes straight on where the block is missing, and offers no fingerprint`() = runTest {
        vault.block = false
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loginSuccess)
        assertNull(viewModel.uiState.value.biometricEnrolCipher)
        assertFalse(viewModel.uiState.value.offersFingerprint)
        verify(setBiometricsEnabled, never()).invoke(any())
    }

    @Test
    fun `the fingerprint is offered with a block, and no longer once its key is invalidated`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.offersFingerprint)

        viewModel.onBiometricCancelled()
        vault.prepared = BiometricVault.UnlockCipher.Invalidated
        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.offersFingerprint)
    }

    @Test
    fun `a cipher the Keystore refuses does not spend the one automatic prompt`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.prepared = BiometricVault.UnlockCipher.Unavailable
        viewModel.loadUserData()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showError)

        vault.prepared = null
        viewModel.loadUserData()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `a tap on the fingerprint that the Keystore refuses says to unlock the phone`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.prepared = BiometricVault.UnlockCipher.Unavailable

        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showError)
        assertEquals("string:${R.string.login_unlock_phone_first}", viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `a second request while a prompt is prepared or shown raises no second one`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        vault.held = CompletableDeferred()
        viewModel.requestBiometricAuthentication()
        viewModel.requestBiometricAuthentication()
        viewModel.loadUserData()
        runCurrent()
        assertEquals(1, vault.prepareUnlockCalls)

        vault.held?.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()

        assertEquals(1, vault.prepareUnlockCalls)
    }

    @Test
    fun `the call's pad has no fingerprint while the phone is locked, and offers it once when that lock goes`() = runTest {
        phone.locked.value = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()
        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(0, vault.prepareUnlockCalls)

        phone.locked.value = false
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.offersFingerprint)
        assertTrue(viewModel.uiState.value.showBiometricPrompt)

        phone.locked.value = true
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)

        phone.locked.value = false
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.offersFingerprint)
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(1, vault.prepareUnlockCalls)
    }

    @Test
    fun `a pad that has gone no longer follows the phone's lock`() = runTest {
        phone.locked.value = true
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()

        viewModel.forgetTypedPin()
        phone.locked.value = false
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(0, phone.locked.subscriptionCount.value)
    }

    @Test
    fun `a fingerprint that passes on the call's pad as the phone is locked opens nothing`() = runTest {
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData(onCallPad = true)
        advanceUntilIdle()

        phone.locked.value = true
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.loginSuccess)
        assertFalse(manager.isAuthenticated.value)
        assertTrue(keyGate.isCleared)
    }

    @Test
    fun `a PIN that passes after its pad has gone opens no session and leaves no keys`() = runTest {
        val check = CompletableDeferred<Unit>()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer {
            check.await()
            keyGate.load(testKeys())
            ValidatePinUseCase.Result.Success
        }
        val viewModel = viewModel()
        viewModel.onPinChange(PIN)
        runCurrent()

        viewModel.forgetTypedPin()
        check.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.loginSuccess)
        assertFalse(manager.isAuthenticated.value)
        assertTrue(keyGate.isCleared)
        // The check itself ran, so the attempt it counted stands
        verify(validatePinUseCase).invoke(ValidatePinUseCase.Params(PIN))
    }

    @Test
    fun `a fingerprint still being opened as its pad goes opens no session`() = runTest {
        val viewModel = viewModel()
        vault.held = CompletableDeferred()
        viewModel.onBiometricSuccess(vault.cipher)
        runCurrent()

        viewModel.forgetTypedPin()
        vault.held?.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.loginSuccess)
        assertFalse(manager.isAuthenticated.value)
        assertTrue(keyGate.isCleared)
    }

    @Test
    fun `should show the authentication failure and clear the pad when the check fails as authentication`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.Error(ValidatePinUseCase.Result.ErrorType.AUTHENTICATION_FAILED))

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("string:${R.string.error_authentication_failed_retry}", state.errorMessage)
        assertTrue(state.shouldResetPin)
    }

    @Test
    fun `should clear the pad and tell the person when the check throws`() = runTest {
        // Given a check that ends in an exception nothing turned into a result
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).doSuspendableAnswer { throw IllegalStateException("keystore is gone") }

        // When
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // Then the pad is empty and the banner was told
        val state = viewModel.uiState.value
        assertEquals(0, state.pinLength)
        assertTrue(state.shouldResetPin)
        verify(errorHandler).handleError(any<com.nyx.nyxchat.domain.model.AppError>(), anyOrNull(), anyOrNull())
    }

    // A new activity over a locked session opens on the login screen, and the lock's own login screen,
    // queued while no activity was there, replaces it at once
    @Test
    fun `should raise no banner when the screen is replaced while it still loads`() = runTest {
        val profile = mock<GetLockScreenProfileUseCase>()
        whenever(profile.invoke()).doSuspendableAnswer { awaitCancellation() }
        val viewModel = viewModel(profile)
        viewModel.loadUserData()
        runCurrent()

        viewModel.viewModelScope.cancel()
        advanceUntilIdle()

        verifyNoInteractions(errorHandler)
    }

    @Test
    fun `should show the PIN pad and no banner when the lock screen profile cannot be read in time`() = runTest {
        val profile = mock<GetLockScreenProfileUseCase>()
        whenever(profile.invoke()).doSuspendableAnswer { withTimeout(1) { awaitCancellation() } }
        val viewModel = viewModel(profile)

        viewModel.loadUserData()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showPinInput)
        assertFalse(viewModel.uiState.value.isLoading)
        verifyNoInteractions(errorHandler)
    }

    // a lost setup flag

    private fun noProfile(): GetLockScreenProfileUseCase = mock<GetLockScreenProfileUseCase>().also {
        runBlocking { whenever(it.invoke()).thenReturn(GetLockScreenProfileUseCase.Result.NoUser) }
    }

    @Test
    fun `should show the PIN pad when no profile can be read`() = runTest {
        val viewModel = viewModel(noProfile())

        viewModel.loadUserData()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertTrue("The PIN pad is not shown", state.showPinInput)
    }

    @Test
    fun `should write the setup flag again when a PIN opens the vault of a device with no profile`() = runTest {
        val viewModel = viewModel(noProfile())
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loginSuccess)
        verify(repairSetupFlag).invoke()
    }

    @Test
    fun `a PIN over a join that did not finish leads back to the join and repairs nothing`() = runTest {
        joinMarker.mark(JoinStage.FILED)
        whenever(join.isPending()).thenReturn(true)
        val viewModel = viewModel(noProfile())
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loginSuccess)
        assertTrue(viewModel.uiState.value.joinPending)
        verifyNoInteractions(repairSetupFlag, recoverInterruptedRestore)
    }

    @Test
    fun `a PIN over a mark whose join is over opens the chats`() = runTest {
        joinMarker.mark(JoinStage.FILED)
        whenever(join.isPending()).thenAnswer {
            joinMarker.clear()
            false
        }
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loginSuccess)
        assertFalse(viewModel.uiState.value.joinPending)
        verifyBlocking(recoverInterruptedRestore) { invoke() }
    }

    @Test
    fun `should not touch the setup flag of a device whose profile reads`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = false))
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loginSuccess)
        verifyNoInteractions(repairSetupFlag)
    }

    @Test
    fun `should not write the setup flag when the PIN is wrong`() = runTest {
        val viewModel = viewModel(noProfile())
        viewModel.loadUserData()
        advanceUntilIdle()
        whenever(validatePinUseCase.invoke(any())).thenReturn(ValidatePinUseCase.Result.InvalidPin)

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        verifyNoInteractions(repairSetupFlag)
    }

    // the biometric block

    @Test
    fun `should offer the biometric prompt only when the vault has a biometric block`() = runTest {
        // Given - biometrics are on, but the vault has no block yet
        vault.block = false
        val viewModel = viewModel(profileWithBiometrics(enabled = true))

        // When
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then - the PIN pad, no prompt, and no cipher was prepared
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.showPinInput)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(0, vault.prepareUnlockCalls)
    }

    @Test
    fun `should hand the prompt the cipher the vault prepared`() = runTest {
        // Given
        val viewModel = viewModel(profileWithBiometrics(enabled = true))

        // When
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(vault.cipher, viewModel.uiState.value.biometricCipher)
        assertFalse(viewModel.uiState.value.showPinInput)
    }

    @Test
    fun `should offer the prompt again after the user came back from the background, not on a plain reload`() = runTest {
        // Given - the prompt was offered and dismissed for the PIN pad
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onBiometricCancelled()

        // When - a reload (a rotation) comes first, then a return from the background
        viewModel.loadUserData()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        viewModel.rearmBiometricPrompt()
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
        assertEquals(2, vault.prepareUnlockCalls)
    }

    @Test
    fun `should show the PIN pad, turn biometrics off and drop the block when the biometric key was invalidated`() = runTest {
        // Given - a new fingerprint was enrolled on the device
        vault.prepared = BiometricVault.UnlockCipher.Invalidated
        val viewModel = viewModel(profileWithBiometrics(enabled = true))

        // When
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then - no login loop: biometrics are off, the block is gone and the PIN pad says why
        val state = viewModel.uiState.value
        assertFalse(state.showBiometricPrompt)
        assertTrue(state.showPinInput)
        assertFalse(state.biometricsEnabled)
        assertTrue(state.showError)
        assertEquals(INVALIDATED_NOTICE, state.errorMessage)
        verify(setBiometricsEnabled).invoke(SetBiometricsEnabledUseCase.Params(false))
        assertEquals(1, vault.removed)
    }

    @Test
    fun `should do the same when the key is invalidated between the prompt and the unlock`() = runTest {
        // Given
        vault.unlockResult = BiometricVault.UnlockResult.INVALIDATED
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // Then - no session, the PIN pad, biometrics off
        assertFalse(viewModel.uiState.value.loginSuccess)
        assertTrue(viewModel.uiState.value.showPinInput)
        verify(setBiometricsEnabled).invoke(SetBiometricsEnabledUseCase.Params(false))
        assertEquals(1, vault.removed)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should fall back to the PIN pad and keep biometrics on when the vault cannot be unlocked`() = runTest {
        // Given
        vault.unlockResult = BiometricVault.UnlockResult.ERROR
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // Then
        assertFalse(viewModel.uiState.value.loginSuccess)
        assertTrue(viewModel.uiState.value.showPinInput)
        verify(setBiometricsEnabled, never()).invoke(any())
        assertEquals(0, vault.removed)
    }

    @Test
    fun `should prompt once more with a fresh cipher when the Keystore dropped the operation`() = runTest {
        // Given
        vault.unlockResult = BiometricVault.UnlockResult.EXPIRED
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        assertEquals(1, vault.prepareUnlockCalls)

        // When
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // Then - a second prompt with a newly prepared cipher and the touch-again hint
        val state = viewModel.uiState.value
        assertEquals(2, vault.prepareUnlockCalls)
        assertTrue(state.showBiometricPrompt)
        assertTrue(state.biometricRetry)
        assertFalse(state.showPinInput)
        assertFalse(state.loginSuccess)
        verify(setBiometricsEnabled, never()).invoke(any())
        assertEquals(0, vault.removed)
    }

    @Test
    fun `should show the PIN pad with a notice on the second expired operation and keep biometrics on`() = runTest {
        // Given
        vault.unlockResult = BiometricVault.UnlockResult.EXPIRED
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // When
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // Then
        val state = viewModel.uiState.value
        assertEquals(2, vault.prepareUnlockCalls)
        assertFalse(state.showBiometricPrompt)
        assertFalse(state.biometricRetry)
        assertTrue(state.showPinInput)
        assertTrue(state.showError)
        assertEquals(FAILED_NOTICE, state.errorMessage)
        verify(setBiometricsEnabled, never()).invoke(any())
        assertEquals(0, vault.removed)
    }

    @Test
    fun `should schedule the re-key without StrongBox when the Keystore refuses the authorised cipher`() = runTest {
        // Given
        vault.unlockResult = BiometricVault.UnlockResult.NOT_AUTHENTICATED
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When
        viewModel.onBiometricSuccess(vault.cipher)
        advanceUntilIdle()

        // Then - the PIN pad says so, nothing is turned off or removed
        val state = viewModel.uiState.value
        assertTrue(vault.rekeyScheduled)
        assertTrue(state.showPinInput)
        assertEquals(FAILED_NOTICE, state.errorMessage)
        assertEquals(1, vault.prepareUnlockCalls)
        verify(setBiometricsEnabled, never()).invoke(any())
        assertEquals(0, vault.removed)
    }

    @Test
    fun `should not log in on a prompt result with no cipher`() = runTest {
        // Given
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When
        viewModel.onBiometricSuccess(null)
        advanceUntilIdle()

        // Then
        assertFalse(viewModel.uiState.value.loginSuccess)
        assertFalse(manager.isAuthenticated.value)
    }

    @Test
    fun `should raise one enrolment prompt after a PIN login when biometrics are on and the block is missing`() = runTest {
        // Given - a migrated user: biometrics on, no block yet
        vault.block = false
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When - the PIN
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // Then - the session is open, HOME waits for the enrolment prompt
        assertNotNull(viewModel.uiState.value.biometricEnrolCipher)
        assertFalse(viewModel.uiState.value.loginSuccess)
        assertTrue(manager.isAuthenticated.value)

        // When - the prompt clears
        viewModel.onBiometricEnrolSuccess(vault.cipher)
        advanceUntilIdle()

        // Then - the keys are wrapped, biometrics stay on, and the login goes to HOME
        assertEquals(1, vault.enrolled)
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertNull(viewModel.uiState.value.biometricEnrolCipher)
        verify(setBiometricsEnabled, never()).invoke(any())
    }

    @Test
    fun `should raise the enrolment prompt once, not at every PIN`() = runTest {
        // Given - biometrics on and a block
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When - the user ignores the fingerprint and types the PIN
        viewModel.switchToPin()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // Then - the block exists, so there is nothing to enrol
        assertNull(viewModel.uiState.value.biometricEnrolCipher)
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertEquals(0, vault.enrolled)
    }

    @Test
    fun `should turn biometrics off and go on to HOME when the enrolment prompt is cancelled`() = runTest {
        // Given
        vault.block = false
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // When
        viewModel.onBiometricEnrolDeclined()
        advanceUntilIdle()

        // Then
        verify(setBiometricsEnabled).invoke(SetBiometricsEnabledUseCase.Params(false))
        assertTrue(viewModel.uiState.value.loginSuccess)
        assertFalse(viewModel.uiState.value.biometricsEnabled)
        assertNull(viewModel.uiState.value.biometricEnrolCipher)
    }

    @Test
    fun `should turn biometrics off and go on to HOME when the keys cannot be wrapped`() = runTest {
        // Given
        vault.block = false
        vault.enrolFailure = IllegalStateException("keystore")
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // When
        viewModel.onBiometricEnrolSuccess(vault.cipher)
        advanceUntilIdle()

        // Then
        verify(setBiometricsEnabled).invoke(SetBiometricsEnabledUseCase.Params(false))
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `should go straight to HOME when the enrolment cipher cannot be made`() = runTest {
        // Given
        vault.block = false
        vault.prepareEnrolFailure = IllegalStateException("keystore")
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        // When
        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        // Then
        verify(setBiometricsEnabled).invoke(SetBiometricsEnabledUseCase.Params(false))
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `an enrolment the Keystore refuses for now goes to HOME and leaves biometrics on`() = runTest {
        vault.block = false
        vault.prepareEnrolFailure = BiometricNotNowException(IllegalStateException())
        manager.setSetupCompletedState(true)
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()

        viewModel.onPinChange(PIN)
        advanceUntilIdle()

        verify(setBiometricsEnabled, never()).invoke(any())
        assertEquals(0, vault.removed)
        assertTrue(viewModel.uiState.value.loginSuccess)
    }

    @Test
    fun `should open the biometric prompt by itself when biometrics are on`() = runTest {
        // Given - a user who unlocks with biometrics
        val viewModel = viewModel(profileWithBiometrics(enabled = true))

        // When - the screen loads the profile
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then - the prompt opens without a tap on the fingerprint button
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `should not reopen the biometric prompt by itself once it was dismissed`() = runTest {
        // Given - the prompt opened by itself and the user dismissed it
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onBiometricCancelled()

        // When - the profile loads again
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then - the prompt stays closed; the fingerprint button still opens it
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        viewModel.requestBiometricAuthentication()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showBiometricPrompt)
    }

    @Test
    fun `should keep the PIN pad the user switched to when the profile loads again`() = runTest {
        val viewModel = viewModel(profileWithBiometrics(enabled = true))
        viewModel.loadUserData()
        advanceUntilIdle()
        viewModel.onBiometricCancelled()
        viewModel.switchToPin()

        viewModel.loadUserData()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.showPinInput)
    }

    @Test
    fun `should not open the biometric prompt when biometrics are off`() = runTest {
        // Given - a user who unlocks with the PIN only
        val viewModel = viewModel(profileWithBiometrics(enabled = false))

        // When - the screen loads the profile
        viewModel.loadUserData()
        advanceUntilIdle()

        // Then - the PIN pad shows and no prompt opens
        assertFalse(viewModel.uiState.value.showBiometricPrompt)
        assertTrue(viewModel.uiState.value.showPinInput)
    }

    private suspend fun profileWithBiometrics(enabled: Boolean): GetLockScreenProfileUseCase = mock<GetLockScreenProfileUseCase>().also {
        whenever(it.invoke()).thenReturn(GetLockScreenProfileUseCase.Result.Success(LockScreenProfile(enabled)))
    }

    private fun viewModel(
        getLockScreenProfileUseCase: GetLockScreenProfileUseCase = mock<GetLockScreenProfileUseCase>(),
    ) = LogInViewModel(
        strings = strings,
        getLockScreenProfileUseCase = getLockScreenProfileUseCase,
        validatePinUseCase = validatePinUseCase,
        getPinAttemptInfoUseCase = getPinAttemptInfoUseCase,
        clearExpiredLockoutUseCase = mock<ClearExpiredLockoutUseCase>(),
        authStateManager = manager,
        recoverInterruptedRestore = recoverInterruptedRestore,
        hasBiometricBlock = HasBiometricBlockUseCase(vault),
        pinBeforeBiometric = PinBeforeBiometricUseCase(vault),
        prepareBiometricUnlock = PrepareBiometricUnlockUseCase(vault),
        unlockWithBiometric = UnlockWithBiometricUseCase(vault),
        prepareBiometricEnrolCipher = PrepareBiometricEnrolCipherUseCase(vault),
        enrollBiometricWrap = EnrollBiometricWrapUseCase(vault),
        removeBiometricBlock = RemoveBiometricBlockUseCase(vault),
        scheduleBiometricRekey = ScheduleBiometricRekeyUseCase(vault),
        setBiometricsEnabled = setBiometricsEnabled,
        repairSetupFlag = repairSetupFlag,
        joinMarker = joinMarker,
        join = { join },
        deviceLockState = phone,
        pinPads = pinPads,
    ).also { it.globalErrorHandler = errorHandler }

    private class FakePhoneLock : DeviceLockState {
        val locked = MutableStateFlow(false)

        override fun hasSecureLockScreen() = true

        override fun isKeyguardLocked() = locked.value

        override fun keyguardLocked(): Flow<Boolean> = locked
    }

    /**
     * A [BiometricVault] with a switch for each answer. A good unlock loads the keys into the gate,
     * as the real vault does.
     */
    private class FakeBiometricVault(private val keyGate: KeyGate) : BiometricVault {
        val cipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
        var block = true
        var prepared: BiometricVault.UnlockCipher? = null
        var unlockResult = BiometricVault.UnlockResult.SUCCESS
        var enrolFailure: Exception? = null
        var prepareEnrolFailure: Exception? = null
        var prepareUnlockCalls = 0

        /** Set, a cipher is prepared or a block opened only once this completes. */
        var held: CompletableDeferred<Unit>? = null
        var rekeyScheduled = false
        var enrolled = 0
        var removed = 0

        var pinFirst = false
        var pinFirstUnlocks = 0

        override suspend fun hasBlock() = block

        override suspend fun pinComesFirst() = pinFirst

        override suspend fun onPinCameFirst() {
            pinFirstUnlocks++
        }

        override suspend fun unsupportedOnThisBuild() = false

        override suspend fun prepareUnlock(): BiometricVault.UnlockCipher {
            prepareUnlockCalls++
            held?.await()
            return prepared ?: BiometricVault.UnlockCipher.Ready(cipher)
        }

        override suspend fun unlock(cipher: Cipher): BiometricVault.UnlockResult {
            held?.await()
            if (unlockResult == BiometricVault.UnlockResult.SUCCESS) keyGate.load(testKeys())
            return unlockResult
        }

        override suspend fun prepareEnrol(): Cipher = prepareEnrolFailure?.let { throw it } ?: cipher

        override suspend fun enrol(cipher: Cipher) {
            enrolFailure?.let { throw it }
            enrolled++
            block = true
        }

        override suspend fun scheduleRekeyWithoutStrongBox() {
            rekeyScheduled = true
        }

        override suspend fun removeBlock() {
            removed++
            block = false
        }
    }

    private fun viewModelWithDigits(): LogInViewModel = viewModel().also { it.onPinChange(PIN.dropLast(1)) }

    @Test
    fun `typed digits leave memory when the pad is gone`() = runTest {
        val viewModel = viewModelWithDigits()

        viewModel.forgetTypedPin()

        assertEquals("", viewModel.typedPin)
    }

    /**
     * Signs in the way a returning user does, then locks at the deadline. The close starts at once
     * and stops in Navia's close, holding the session's moves until [naviaClosing] completes.
     */
    private suspend fun TestScope.lockWithTheCloseRunning() {
        manager.setSetupCompletedState(true)
        keyGate.load(testKeys())
        manager.onLoginSuccess()
        advanceUntilIdle()
        assertTrue(manager.onLocked())
        runCurrent()
        verify(naviaInitializer).cleanupOnLogout()
        assertFalse(manager.isAuthenticated.value)
    }

    /**
     * Records `isAuthenticated` and whether the key gate is open at the moment `loginSuccess` first
     * reads true, as HOME sees it: HOME's screens read the database, whose key the gate lets through.
     */
    private fun TestScope.recordAuthenticatedAtLoginSuccess(viewModel: LogInViewModel): List<Pair<Boolean, Boolean>> {
        val seen = mutableListOf<Pair<Boolean, Boolean>>()
        launch {
            viewModel.uiState.first { it.loginSuccess }
            seen += manager.isAuthenticated.value to keyGate.isOpen
        }
        return seen
    }
}
