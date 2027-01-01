package com.nyx.nyxchat.ui.login

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.ChatsRefusedException
import com.nyx.nyxchat.domain.auth.ChatsUnreadableException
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
import com.nyx.nyxchat.domain.backup.RecoverInterruptedRestoreUseCase
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.onboarding.usecase.RepairSetupFlagUseCase
import com.nyx.nyxchat.domain.security.DeviceLockState
import com.nyx.nyxchat.domain.security.usecase.SetBiometricsEnabledUseCase
import com.nyx.nyxchat.domain.user.usecase.GetLockScreenProfileUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.base.isCancellation
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.inject.Inject

data class LogInUiState(
    val isLoading: Boolean = true,
    val biometricsEnabled: Boolean = false,
    val showPinInput: Boolean = false,
    val pinLength: Int = 0, // Only track length, not the actual PIN
    val showError: Boolean = false,
    val errorMessage: String = "",
    val loginSuccess: Boolean = false,
    /** The PIN opened an install whose join to an account did not finish: it goes on to the code, not to the chats. */
    val joinPending: Boolean = false,
    val showBiometricPrompt: Boolean = false,
    val isLockedOut: Boolean = false,
    val lockoutMessage: String = "",
    val lockoutTimeOnly: String = "",
    val lockoutSeconds: Long = 0,
    val remainingAttempts: Int = AppConstants.Security.MAX_PIN_ATTEMPTS,
    val showWrongPinModal: Boolean = false,
    val shouldResetPin: Boolean = false,
    /** The decrypt cipher the login prompt's `CryptoObject` wraps; set with [showBiometricPrompt]. */
    val biometricCipher: Cipher? = null,
    /** True while the login prompt is the second try after the Keystore dropped the first, so it asks to touch the sensor again. */
    val biometricRetry: Boolean = false,
    /** The PIN pad came before the fingerprint, and says why; its fingerprint key opens the prompt. */
    val pinFirst: Boolean = false,
    /** The encrypt cipher of the one-time enrolment prompt that follows a PIN login; null when none is due. */
    val biometricEnrolCipher: Cipher? = null,
    /** The Keystore still takes the unlocked phone for locked, so the system is to ask for the phone's own PIN or pattern. */
    val phoneUnlockDue: Boolean = false,
    /** This build cannot read the chats on the phone, and the person is asked to update. */
    val chatsUnreadable: Boolean = false,
    /** The database with the chats is damaged, found at this PIN or in the session it opened. */
    val chatsDamaged: Boolean = false,
    /** Biometrics are on and the vault has a block for them, so the PIN pad shows the fingerprint key. On the call's pad only while the phone's own lock is off. */
    val offersFingerprint: Boolean = false,
) {
    /** The system's fingerprint sheet is up, for the unlock or for the enrolment after a PIN. */
    val isBiometricSheetOpen: Boolean get() = showBiometricPrompt || biometricEnrolCipher != null
}

@HiltViewModel
class LogInViewModel
@Inject
constructor(
    // The texts the state carries as strings, in the language picked in Nyx on every API level
    private val strings: AppLanguageStrings,
    private val getLockScreenProfileUseCase: GetLockScreenProfileUseCase,
    private val validatePinUseCase: ValidatePinUseCase,
    private val getPinAttemptInfoUseCase: GetPinAttemptInfoUseCase,
    private val clearExpiredLockoutUseCase: ClearExpiredLockoutUseCase,
    private val authStateManager: AuthenticationStateManager,
    private val recoverInterruptedRestore: RecoverInterruptedRestoreUseCase,
    private val hasBiometricBlock: HasBiometricBlockUseCase,
    private val pinBeforeBiometric: PinBeforeBiometricUseCase,
    private val prepareBiometricUnlock: PrepareBiometricUnlockUseCase,
    private val unlockWithBiometric: UnlockWithBiometricUseCase,
    private val prepareBiometricEnrolCipher: PrepareBiometricEnrolCipherUseCase,
    private val enrollBiometricWrap: EnrollBiometricWrapUseCase,
    private val removeBiometricBlock: RemoveBiometricBlockUseCase,
    private val scheduleBiometricRekey: ScheduleBiometricRekeyUseCase,
    private val setBiometricsEnabled: SetBiometricsEnabledUseCase,
    private val repairSetupFlag: RepairSetupFlagUseCase,
    private val joinMarker: JoinMarker,
    private val join: dagger.Lazy<JoinAccountUseCase>,
    private val deviceLockState: DeviceLockState,
    private val pinPads: PinPads,
) : BaseViewModel() {
    private val _uiState = MutableStateFlow(LogInUiState())
    val uiState: StateFlow<LogInUiState> = _uiState.asStateFlow()

    // No profile could be read although the login was reached: the setup flag is lost while the key
    // vault is committed. The PIN that opens the vault writes the flag again.
    private var setupFlagLost = false

    /**
     * The digits typed so far, kept in memory only so a rotation of the screen does not empty the
     * pad: never in [uiState], never saved with the instance state, and gone once a check starts
     * or the pad resets.
     */
    var typedPin: String = ""
        private set

    /** The PIN whose check waits for the phone's own ([LogInUiState.phoneUnlockDue]), in memory until that is answered. */
    private var pinOnHold: String? = null

    /** Counted up as a pad goes, so that a check which ends afterwards holds no PIN. */
    private var padsGone = 0

    // The biometric prompt opens by itself once per visit to this screen. Dismissing it leaves
    // the fingerprint button to open it again, and a reload must not reopen it uninvited.
    private var biometricPromptOffered = false

    // A lockout at load took the fingerprint away without using up the offer; the end of the lockout gives it back
    private var biometricWaitsOnLockout = false

    // The prompt is repeated once per visit when the Keystore dropped its operation while it waited
    private var biometricRetried = false

    // Biometrics are on but the vault has no biometric block yet: one whose Keystore
    // key a new enrolment invalidated and the user turned on again.
    // The PIN login that follows raises one enrolment prompt, exactly once.
    private var biometricEnrolDue = false

    // The pad over a call. It raises no enrolment prompt, since the caller waits and the login screen offers it at its next PIN. It can
    // stand over the phone's own lock, where one touch must not open Nyx, so it has the fingerprint only while that lock is off
    private var onCallPad = false
    private var lockWatch: Job? = null

    /** The job that makes a cipher for the prompt; a cancelled one no longer counts. */
    private var preparation: Job? = null

    // The fingerprint button was tapped while a cipher was being made, which then answers the tap
    private var isTapWaiting = false

    // A refusal of the Keystore that can pass gets one quiet second try per visit ([tryAgainLater])
    private var secondTry: Job? = null
    private var isSecondTrySpent = false

    /** This view model's pad among those alive at once. */
    private val onScreen = object : PinPads.Pad {
        override val isPinUnderWay: Boolean get() = typedPin.isNotEmpty() || isValidating || pinOnHold != null || isBiometricUnlocking
    }

    /** A second prompt beside the first would take both down. */
    private val isPromptUnderWay: Boolean get() = preparation?.isActive == true || _uiState.value.showBiometricPrompt

    /** A PIN is being checked, waits for the phone's own or has opened Nyx. */
    private val isPinSettling: Boolean get() = isValidating || pinOnHold != null || _uiState.value.loginSuccess

    private val isFingerprintBarred: Boolean get() = onCallPad && deviceLockState.isKeyguardLocked()

    /**
     * A prompt nobody tapped for is for the pad in front alone, over no PIN on any pad, no session that is open already and no modal.
     * A session still opening has a PIN or a fingerprint under way on one of the pads.
     */
    private val mayPromptUntapped: Boolean
        get() {
            val state = _uiState.value
            return typedPin.isEmpty() &&
                pinPads.isInFront(onScreen) &&
                !pinPads.isPinUnderWayBeside(onScreen) &&
                !(authStateManager.isFullyAuthenticated() && !authStateManager.isBehindPin()) &&
                !(state.showWrongPinModal || state.chatsUnreadable || state.chatsDamaged)
        }

    private var isCountdownRunning = false

    // A PIN is being checked. The check counts its attempt before it runs, and a lockout that
    // the fifth attempt writes then shows in the attempt flow even if the PIN turns out right;
    // the check's own result is what the screen shows.
    @Volatile
    private var isValidating = false

    // A fingerprint unlock is running; it can wait behind a running backup or transfer
    private var isBiometricUnlocking = false

    /**
     * Formats lockout time into a human-readable string using proper pluralization.
     *
     * @param seconds Number of seconds to format
     * @return Formatted string like "30 seconds", "5 minutes", or "2 hours"
     */
    private fun formatLockoutTime(seconds: Long): String = when {
        seconds <= 1 -> "" // Don't show anything for 1 second or less
        seconds < 60 -> strings.getQuantityString(R.plurals.lockout_seconds, seconds.toInt())
        seconds < 3600 -> strings.getQuantityString(R.plurals.lockout_minutes, (seconds / 60).toInt())
        else -> strings.getQuantityString(R.plurals.lockout_hours, (seconds / 3600).toInt())
    }

    init {
        observePinAttempts()
        viewModelScope.launch {
            authStateManager.chatsDamaged.collect { if (it) showChatsDamaged() }
        }
    }

    private fun observePinAttempts() {
        viewModelScope.launch {
            getPinAttemptInfoUseCase().collect { info ->
                if (isValidating) return@collect
                val timeFormatted = formatLockoutTime(info.remainingLockoutSeconds)

                _uiState.value =
                    _uiState.value.copy(
                        isLockedOut = info.isLockedOut,
                        lockoutMessage =
                        if (info.isLockedOut) {
                            strings.getString(R.string.login_lockout_message, timeFormatted)
                        } else {
                            ""
                        },
                        lockoutTimeOnly = timeFormatted,
                        lockoutSeconds = info.remainingLockoutSeconds,
                        remainingAttempts = info.remainingAttempts,
                    )

                // Show modal immediately if already locked out when screen loads
                if (info.isLockedOut && !_uiState.value.showWrongPinModal) {
                    _uiState.value = _uiState.value.copy(showWrongPinModal = true)
                }

                // Start countdown timer if locked out
                if (info.isLockedOut) {
                    startLockoutCountdown()
                }
            }
        }
    }

    private fun startLockoutCountdown() {
        if (isCountdownRunning) return

        isCountdownRunning = true
        viewModelScope.launch {
            while (_uiState.value.isLockedOut) {
                val info = getPinAttemptInfoUseCase().first()

                // One second left counts as expired, so the UI never shows 0
                if (!info.isLockedOut || info.remainingLockoutSeconds <= 1) {
                    // Lockout expired or about to expire - clear it from storage and reset UI to clean state
                    clearExpiredLockoutUseCase()
                    _uiState.value =
                        _uiState.value.copy(
                            isLockedOut = false,
                            lockoutMessage = "",
                            lockoutTimeOnly = "",
                            lockoutSeconds = 0,
                            showError = false,
                            errorMessage = "",
                            showWrongPinModal = false, // Close the modal
                            pinLength = 0, // Reset PIN length to 0 immediately
                            shouldResetPin = true, // Reset PIN input field
                            remainingAttempts = AppConstants.Security.MAX_PIN_ATTEMPTS, // Reset attempts to full
                        )
                    break
                }

                // Update the countdown message (only show if more than 1 second remaining)
                val timeFormatted = formatLockoutTime(info.remainingLockoutSeconds)
                _uiState.value =
                    _uiState.value.copy(
                        lockoutMessage = strings.getString(R.string.login_lockout_message, timeFormatted),
                        lockoutTimeOnly = timeFormatted,
                        lockoutSeconds = info.remainingLockoutSeconds,
                    )

                // Wait before updating again
                delay(AppConstants.UI.COUNTDOWN_INTERVAL_MS)
            }
            isCountdownRunning = false
            if (biometricWaitsOnLockout && !_uiState.value.isLockedOut) {
                biometricWaitsOnLockout = false
                biometricPromptOffered = true
                launchWithErrorHandling(showGlobalBanner = false) { offerPrompt(promptNow = false, byItself = true) }
            }
        }
    }

    /**
     * Loads whether biometrics unlock the app, which picks the layout. Only the lock screen's
     * profile is read: the display name and avatar are in the database, which the PIN opens, so
     * the greeting has no name. A failure shows the PIN pad, which works without any of it, so it
     * raises no banner. [onCallPad] is the pad over a call: no enrolment, and no fingerprint over the phone's lock.
     */
    fun loadUserData(onCallPad: Boolean = false) {
        this.onCallPad = onCallPad
        onPadInFront()
        launchWithErrorHandling(showGlobalBanner = false) {
            try {
                when (val result = getLockScreenProfileUseCase()) {
                    is GetLockScreenProfileUseCase.Result.Success -> {
                        val profile = result.profile
                        val pinShown = _uiState.value.showPinInput
                        _uiState.value =
                            _uiState.value.copy(
                                // The spinner stays while the biometric cipher is prepared, so the PIN pad does not flash
                                isLoading = profile.biometricsEnabled && !onCallPad,
                                biometricsEnabled = profile.biometricsEnabled,
                                showPinInput = true,
                            )
                        if (profile.biometricsEnabled && onCallPad) {
                            followPhoneLock()
                        } else if (profile.biometricsEnabled) {
                            try {
                                prepareBiometricLogin(pinShown)
                            } finally {
                                _uiState.value = _uiState.value.copy(isLoading = false)
                            }
                        }
                    }
                    is GetLockScreenProfileUseCase.Result.NoUser -> {
                        // No profile is readable: the setup flag is lost while the vault is committed
                        // (the start check sent us here). The PIN pad still shows, and the PIN that
                        // opens the vault writes the flag again.
                        setupFlagLost = true
                        _uiState.value =
                            _uiState.value.copy(
                                isLoading = false,
                                biometricsEnabled = false,
                                showPinInput = true,
                            )
                    }
                }
            } catch (e: Exception) {
                // The screen was replaced while it loaded, as when the lock's own login screen
                // lands on the one a new activity opened on
                if (e.isCancellation) throw e
                _uiState.value =
                    _uiState.value.copy(
                        isLoading = false,
                        biometricsEnabled = false,
                        showPinInput = true,
                    )
                handleError(e, showGlobalBanner = false)
            }
        }
    }

    /**
     * Offers the fingerprint login when biometrics are on and the vault has a biometric block; the
     * prompt opens by itself once per visit. Without a block the PIN pad stays and the PIN login
     * enrols one ([biometricEnrolDue]). A key a new biometric enrolment invalidated turns
     * biometrics off and says so. Where the PIN comes first ([PinBeforeBiometricUseCase]) the pad
     * stays and the prompt waits for its fingerprint key. A reload after the prompt was offered keeps
     * the page the user was on, as [pinShown] says.
     */
    private suspend fun prepareBiometricLogin(pinShown: Boolean) {
        // A key that has to be made again is not offered either; the PIN login enrols the new one
        if (biometricEnrolDue || !hasBiometricBlock()) {
            biometricEnrolDue = true
            return
        }
        if (isFingerprintBarred) return withdrawFingerprint()
        _uiState.value = _uiState.value.copy(offersFingerprint = true)
        if (biometricPromptOffered) {
            _uiState.value = _uiState.value.copy(showPinInput = pinShown)
            return
        }
        biometricPromptOffered = true
        val pinFirst = pinBeforeBiometric.isDue()
        _uiState.value = _uiState.value.copy(pinFirst = pinFirst)
        if (pinFirst || isPromptUnderWay) return
        // The notice about damaged chats is read first; the fingerprint button opens the prompt
        offerPrompt(promptNow = !_uiState.value.chatsDamaged, byItself = true)
    }

    /** The call pad's fingerprint comes and goes with the phone's own lock, until the pad goes. */
    private fun followPhoneLock() {
        lockWatch?.cancel()
        lockWatch = viewModelScope.launch {
            deviceLockState.keyguardLocked().collect { locked ->
                try {
                    if (locked) withdrawFingerprint() else prepareBiometricLogin(pinShown = true)
                } catch (e: Exception) {
                    if (e.isCancellation) throw e
                    handleError(e, showGlobalBanner = false)
                }
            }
        }
    }

    private fun withdrawFingerprint() {
        // The pad that comes back has a second try of its own
        secondTry?.cancel()
        isSecondTrySpent = false
        _uiState.value =
            _uiState.value.copy(
                offersFingerprint = false,
                showPinInput = true,
                showBiometricPrompt = false,
                biometricCipher = null,
                biometricRetry = false,
            )
    }

    private suspend fun offerPrompt(promptNow: Boolean, byItself: Boolean = false) {
        val job = currentCoroutineContext().job
        preparation = job
        try {
            preparePrompt(promptNow, byItself)
        } finally {
            if (preparation === job) {
                preparation = null
                isTapWaiting = false
            }
        }
    }

    /**
     * Prepares a decrypt cipher and shows the fingerprint screen, with the prompt when [promptNow] or the fingerprint button was
     * tapped. No prompt is raised over a PIN that is settling; an offer made [byItself] stays off typed digits too, and one nobody
     * tapped for is raised only where it [mayPromptUntapped]. Either leaves the pad with the button.
     */
    private suspend fun preparePrompt(promptNow: Boolean, byItself: Boolean) {
        if (isFingerprintBarred) return withdrawFingerprint()
        if (_uiState.value.isLockedOut) {
            // The PIN lockout covers the fingerprint too; the offer is not spent
            biometricWaitsOnLockout = true
            biometricPromptOffered = false
            _uiState.value = _uiState.value.copy(showPinInput = true)
            return
        }
        val prepared = prepareBiometricUnlock()
        // The phone can lock while the cipher is made
        if (isFingerprintBarred) return withdrawFingerprint()
        val tapped = isTapWaiting
        when (prepared) {
            is BiometricVault.UnlockCipher.Ready -> {
                // The refusal has passed
                secondTry?.cancel()
                val isOverDigits = byItself && !tapped && typedPin.isNotEmpty()
                val isUnwelcome = promptNow && !tapped && !mayPromptUntapped
                if (isPinSettling || isOverDigits || isUnwelcome) {
                    _uiState.value = _uiState.value.copy(biometricRetry = false)
                    return
                }
                // The pad gives way to the fingerprint screen, and its digits go with it; the call's pad stays
                if (tapped && !onCallPad) typedPin = ""
                // A prompt shown is the one of this visit: dismissed, it does not open again by itself
                if (promptNow || tapped) biometricPromptOffered = true
                _uiState.value = _uiState.value.copy(
                    showPinInput = false,
                    showBiometricPrompt = promptNow || tapped,
                    biometricCipher = prepared.cipher,
                )
            }
            BiometricVault.UnlockCipher.Invalidated -> onBiometricInvalidated()
            BiometricVault.UnlockCipher.Unavailable -> {
                // A refusal that can pass does not spend the one prompt raised by itself
                biometricPromptOffered = false
                _uiState.value = _uiState.value.copy(showPinInput = true)
                if (tapped) {
                    _uiState.value =
                        _uiState.value.copy(showError = true, errorMessage = strings.getString(R.string.login_unlock_phone_first))
                } else {
                    tryAgainLater(promptNow)
                }
            }
        }
    }

    /** The second try waits until the phone says it is unlocked, and a moment more for the Keystore to hear of it. */
    private fun tryAgainLater(promptNow: Boolean) {
        if (isSecondTrySpent) return
        isSecondTrySpent = true
        secondTry = launchWithErrorHandling(showGlobalBanner = false) {
            deviceLockState.keyguardLocked().first { !it }
            delay(AppConstants.UI.BIOMETRIC_SECOND_TRY_DELAY_MS)
            val state = _uiState.value
            if (state.offersFingerprint && !state.loginSuccess && !isPromptUnderWay) offerPrompt(promptNow, byItself = true)
        }
    }

    /**
     * The biometric key is gone: biometrics go off, the block goes, and the PIN pad says why. All of it or nothing: the second
     * try that found the key is dropped by a digit typed meanwhile.
     */
    private suspend fun onBiometricInvalidated() = withContext(NonCancellable) {
        setBiometricsEnabled(SetBiometricsEnabledUseCase.Params(false))
        removeBiometricBlock()
        _uiState.value =
            _uiState.value.copy(
                biometricsEnabled = false,
                offersFingerprint = false,
                pinFirst = false,
                showPinInput = true,
                showBiometricPrompt = false,
                biometricCipher = null,
                showError = true,
                errorMessage = strings.getString(R.string.login_biometric_invalidated_notice),
            )
    }

    fun onPinChange(newPin: String) {
        onPadInFront()
        // The person is on the PIN; the fingerprint button is there for them
        secondTry?.cancel()
        typedPin = newPin
        // Only update the length in UI state, not the actual PIN
        _uiState.value =
            _uiState.value.copy(
                pinLength = newPin.length,
                showError = false,
                errorMessage = "",
            )

        if (newPin.length == AppConstants.Security.PIN_LENGTH) {
            // Immediately validate and clear from memory
            validatePin(newPin)
        }
    }

    /**
     * Starts the check of a PIN unless one is already running: every check counts an attempt, so a
     * second call during the Argon2 check would burn a second attempt for the one PIN typed. The
     * flag is set before the launch, so a second call in the same frame is turned away too. The phone's
     * own unlock is asked for once per typed PIN ([mayAskPhone]).
     */
    private fun validatePin(enteredPin: String, mayAskPhone: Boolean = true) {
        if (isValidating) return
        isValidating = true
        typedPin = ""
        val pad = padsGone
        launchWithErrorHandling(onError = { resetPinPad() }) {
            try {
                checkPin(enteredPin, mayAskPhone) { pad == padsGone }
            } catch (e: ChatsRefusedException) {
                showChatsRefused(e)
            } finally {
                isValidating = false
            }
        }
    }

    /** The system's prompt for the phone's own PIN has ended; once it passed, the Keystore opens and the PIN on hold is checked again. */
    fun onPhoneUnlockAnswered(unlocked: Boolean) {
        val pin = pinOnHold ?: return
        pinOnHold = null
        _uiState.value = _uiState.value.copy(phoneUnlockDue = false)
        if (unlocked) validatePin(pin, mayAskPhone = false)
    }

    /** The digits and a PIN on hold leave memory: the pad is gone for good, which this view model may outlive. */
    fun forgetTypedPin() {
        padsGone++
        lockWatch?.cancel()
        secondTry?.cancel()
        pinOnHold = null
        typedPin = ""
        pinPads.gone(onScreen)
    }

    override fun onCleared() {
        forgetTypedPin()
        super.onCleared()
    }

    private suspend fun checkPin(enteredPin: String, mayAskPhone: Boolean, isPadThere: () -> Boolean) {
        // The unlock and the start of the session are one step, so the close of a lock cannot
        // zero the keys between them. Navia initialises for returning users inside it.
        // It runs before loginSuccess, which navigates to HOME: the session is open
        // before HOME shows, even when the close of a lock still holds the start up.
        var dropped = false
        val unlocked = authStateManager.unlockAndStartSession(
            unlock = { validatePinUseCase(ValidatePinUseCase.Params(enteredPin)) },
            opened = { it is ValidatePinUseCase.Result.Success },
            wanted = { isPadThere().also { dropped = !it } },
        )
        // The pad went while the check ran: the attempt counted, and nothing opens
        if (dropped) return
        when (val result = unlocked) {
            is ValidatePinUseCase.Result.Success -> {
                recoverUnlessJoining()
                // A setup flag that was lost is written again, so the profile reads next time
                if (setupFlagLost && joinMarker.stage() == null) {
                    repairSetupFlag()
                    setupFlagLost = false
                }

                if (_uiState.value.pinFirst) pinBeforeBiometric.onUnlocked()

                // The keys are in the gate: a biometric block is wrapped before HOME shows
                if (biometricEnrolDue && !onCallPad) startBiometricEnrol() else finishLogin()
            }
            is ValidatePinUseCase.Result.InvalidPin -> {
                val attemptInfo = getPinAttemptInfoUseCase().first()
                val remainingAttempts = attemptInfo.remainingAttempts

                // Show modal warning when user has only 1 attempt left before lockout
                val shouldShowModal = remainingAttempts == 1

                val errorMessage =
                    when {
                        shouldShowModal -> "" // No inline error when modal shows
                        remainingAttempts > 1 -> strings.getQuantityString(R.plurals.login_pin_attempts_remaining, remainingAttempts)
                        else -> strings.getString(R.string.error_pin_incorrect_retry)
                    }

                _uiState.value =
                    _uiState.value.copy(
                        showError = !shouldShowModal && errorMessage.isNotEmpty(),
                        errorMessage = errorMessage,
                        pinLength = 0,
                        showWrongPinModal = shouldShowModal,
                        shouldResetPin = true,
                    )
            }
            is ValidatePinUseCase.Result.LockedOut -> {
                _uiState.value =
                    _uiState.value.copy(
                        showError = false, // Don't show inline error when locked out
                        errorMessage = "",
                        pinLength = 0,
                        isLockedOut = true,
                        showWrongPinModal = true, // Show modal immediately for lockout
                    )
                startLockoutCountdown()
            }
            is ValidatePinUseCase.Result.Error -> {
                // A check that could not run (the Keystore or the storage failed) is no wrong PIN:
                // it says so and clears the pad, so the person retypes against a clean field
                val errorRes = when (result.errorType) {
                    ValidatePinUseCase.Result.ErrorType.AUTHENTICATION_FAILED -> R.string.error_authentication_failed_retry
                    ValidatePinUseCase.Result.ErrorType.VALIDATION_ERROR -> R.string.login_pin_check_failed
                    ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED -> R.string.login_unlock_phone_first
                }
                val asksPhone = mayAskPhone && isPadThere() && result.errorType == ValidatePinUseCase.Result.ErrorType.DEVICE_UNLOCK_NEEDED
                if (asksPhone) pinOnHold = enteredPin
                _uiState.value =
                    _uiState.value.copy(
                        showError = true,
                        errorMessage = strings.getString(errorRes),
                        pinLength = 0,
                        shouldResetPin = true,
                        phoneUnlockDue = asksPhone,
                    )
            }
        }
    }

    /** The gate is open: an interrupted restore's leftovers go before HOME shows. What a join filed is the join's to undo, and it may still be running. */
    private suspend fun recoverUnlessJoining() {
        if (joinMarker.stage() == null || !join.get().isPending()) recoverInterruptedRestore()
    }

    /** On to HOME, or back to a join that is not complete, unless the session it opened is already locked over its damaged database. */
    private fun finishLogin() {
        if (!authStateManager.chatsDamaged.value) _uiState.value = _uiState.value.copy(loginSuccess = true, joinPending = joinMarker.stage() != null)
    }

    private fun showChatsRefused(refusal: ChatsRefusedException) = when (refusal) {
        is ChatsUnreadableException -> {
            showOnPinPad(R.string.chats_unreadable)
            _uiState.value = _uiState.value.copy(chatsUnreadable = true)
        }
        is ChatsDamagedException -> showChatsDamaged()
    }

    private fun showChatsDamaged() {
        showOnPinPad(R.string.chats_damaged_title)
        _uiState.value = _uiState.value.copy(chatsDamaged = true, loginSuccess = false)
    }

    /** The PIN was right and the database stays closed. The pad says it too, for the call's PIN step, which has no modal. */
    private fun showOnPinPad(message: Int) {
        typedPin = ""
        _uiState.value = _uiState.value.copy(
            showPinInput = true,
            pinLength = 0,
            shouldResetPin = true,
            showError = true,
            errorMessage = strings.getString(message),
        )
    }

    fun onChatsUnreadableDismissed() {
        _uiState.value = _uiState.value.copy(chatsUnreadable = false)
    }

    fun onChatsDamagedDismissed() {
        _uiState.value = _uiState.value.copy(chatsDamaged = false)
    }

    /** Empties the PIN pad after a check that ended without an answer. */
    private fun resetPinPad() {
        typedPin = ""
        _uiState.value = _uiState.value.copy(pinLength = 0, shouldResetPin = true)
    }

    fun switchToPin() {
        _uiState.value =
            _uiState.value.copy(
                showPinInput = true,
                pinLength = 0,
                showError = false,
                errorMessage = "",
            )
    }

    /** The screen with this view model's pad came to the front, or the person used it. */
    fun onPadInFront() = pinPads.inFront(onScreen)

    /** The fingerprint button: a prompt needs a fresh cipher, since one serves a single prompt. */
    fun requestBiometricAuthentication() {
        onPadInFront()
        if (isValidating || _uiState.value.showBiometricPrompt) return
        isTapWaiting = true
        // A cipher being made, as by the second try, answers this tap
        if (preparation?.isActive == true) return
        secondTry?.cancel()
        // Set from the launch, so that a second tap in the same frame is turned away too
        preparation = launchWithErrorHandling { offerPrompt(promptNow = true) }
    }

    /**
     * The login prompt succeeded. [cipher] is the one its `CryptoObject` carried, now authorised:
     * it opens the vault's biometric block, which loads the data keys into the key gate.
     */
    fun onBiometricSuccess(cipher: Cipher?) {
        onPadInFront()
        val pad = padsGone
        launchWithErrorHandling {
            _uiState.value = _uiState.value.copy(showBiometricPrompt = false, biometricCipher = null)
            if (cipher == null) {
                _uiState.value = _uiState.value.copy(showPinInput = true)
                return@launchWithErrorHandling
            }
            isBiometricUnlocking = true
            try {
                unlockWithFingerprint(cipher) { pad == padsGone && !isFingerprintBarred }
            } catch (e: ChatsRefusedException) {
                showChatsRefused(e)
            } finally {
                isBiometricUnlocking = false
            }
        }
    }

    private suspend fun unlockWithFingerprint(cipher: Cipher, isWanted: () -> Boolean) {
        // One step with the session start; see validatePin
        var dropped = false
        val unlocked = authStateManager.unlockAndStartSession(
            unlock = { unlockWithBiometric(UnlockWithBiometricUseCase.Params(cipher)) },
            opened = { it == UnlockWithBiometricUseCase.Result.Success },
            wanted = { isWanted().also { dropped = !it } },
        )
        if (dropped) return
        when (unlocked) {
            UnlockWithBiometricUseCase.Result.Success -> {
                recoverUnlessJoining()
                finishLogin()
            }
            UnlockWithBiometricUseCase.Result.Invalidated -> onBiometricInvalidated()
            UnlockWithBiometricUseCase.Result.Expired -> retryBiometricOrFallBack()
            UnlockWithBiometricUseCase.Result.NotAuthenticated -> {
                scheduleBiometricRekey()
                biometricEnrolDue = true
                fallBackToPin()
                _uiState.value = _uiState.value.copy(offersFingerprint = false)
            }
            UnlockWithBiometricUseCase.Result.Error -> fallBackToPin()
        }
    }

    /**
     * The user left the screen for the background: the next load offers the fingerprint prompt
     * again, as an unlock after a lock does. A rotation does not call this. Nothing is re-armed
     * while an unlock or the login is under way, or the enrolment prompt is due, so no second
     * prompt can queue a second unlock.
     */
    fun rearmBiometricPrompt() {
        secondTry?.cancel()
        isSecondTrySpent = false
        val state = _uiState.value
        if (isValidating || isBiometricUnlocking || state.loginSuccess || state.biometricEnrolCipher != null) return
        biometricPromptOffered = false
        biometricRetried = false
    }

    fun onBiometricCancelled() {
        _uiState.value = _uiState.value.copy(showBiometricPrompt = false, biometricCipher = null, biometricRetry = false)
    }

    /** One more prompt with a fresh cipher after the Keystore dropped the idle operation; the second failure shows the PIN pad. */
    private suspend fun retryBiometricOrFallBack() {
        if (biometricRetried) {
            fallBackToPin()
            return
        }
        biometricRetried = true
        _uiState.value = _uiState.value.copy(biometricRetry = true)
        offerPrompt(promptNow = true)
    }

    /** The PIN pad with a notice, so a failed fingerprint login is never silent. Biometrics and the block stay. */
    private fun fallBackToPin() {
        _uiState.value =
            _uiState.value.copy(
                showPinInput = true,
                showBiometricPrompt = false,
                biometricCipher = null,
                biometricRetry = false,
                showError = true,
                errorMessage = strings.getString(R.string.login_biometric_failed_notice),
            )
    }

    /** Raises the one enrolment prompt after a PIN login; without a cipher biometrics go off, unless it is refused for now only. */
    private suspend fun startBiometricEnrol() {
        biometricEnrolDue = false
        when (val prepared = prepareBiometricEnrolCipher()) {
            is PrepareBiometricEnrolCipherUseCase.Result.Ready ->
                _uiState.value = _uiState.value.copy(biometricEnrolCipher = prepared.cipher)
            PrepareBiometricEnrolCipherUseCase.Result.Error, PrepareBiometricEnrolCipherUseCase.Result.Unsupported -> declineBiometricEnrol()
            // The setting stays on, so the next PIN login offers it again
            PrepareBiometricEnrolCipherUseCase.Result.NotNow -> finishLogin()
        }
    }

    /** The enrolment prompt succeeded: the data keys in the gate are wrapped under its cipher. */
    fun onBiometricEnrolSuccess(cipher: Cipher?) {
        launchWithErrorHandling {
            _uiState.value = _uiState.value.copy(biometricEnrolCipher = null)
            if (cipher != null && enrollBiometricWrap(EnrollBiometricWrapUseCase.Params(cipher)) == EnrollBiometricWrapUseCase.Result.Success) {
                finishLogin()
            } else {
                declineBiometricEnrol()
            }
        }
    }

    /** The enrolment prompt was cancelled or failed: biometrics go off and the login goes on. */
    fun onBiometricEnrolDeclined() {
        launchWithErrorHandling {
            _uiState.value = _uiState.value.copy(biometricEnrolCipher = null)
            declineBiometricEnrol()
        }
    }

    private suspend fun declineBiometricEnrol() {
        setBiometricsEnabled(SetBiometricsEnabledUseCase.Params(false))
        removeBiometricBlock()
        _uiState.value = _uiState.value.copy(biometricsEnabled = false, biometricEnrolCipher = null)
        finishLogin()
    }

    fun onWrongPinModalDismissed() {
        _uiState.value =
            _uiState.value.copy(
                showWrongPinModal = false,
                shouldResetPin = if (!_uiState.value.isLockedOut) true else false, // Only reset if not locked out
            )
    }

    fun onPinResetHandled() {
        typedPin = ""
        _uiState.value = _uiState.value.copy(shouldResetPin = false)
    }
}
