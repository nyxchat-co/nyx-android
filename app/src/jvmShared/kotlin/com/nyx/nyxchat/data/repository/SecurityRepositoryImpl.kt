package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.data.security.RootDetector
import com.nyx.nyxchat.domain.auth.model.PinAttemptInfo
import com.nyx.nyxchat.domain.model.AuthenticationResult
import com.nyx.nyxchat.domain.model.FailureReason
import com.nyx.nyxchat.domain.repository.DuressPinChange
import com.nyx.nyxchat.domain.repository.PinChange
import com.nyx.nyxchat.domain.repository.SecurityRepository
import com.nyx.nyxchat.domain.security.DuressResponse
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.PerformanceTracker
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.security.GeneralSecurityException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of SecurityRepository that manages security-related operations.
 *
 * This repository handles:
 * - PIN verification and management
 * - Biometric authentication settings
 * - Device and app integrity checks
 * - Failed authentication attempt tracking
 *
 * @property userPreferences Storage for user security preferences
 * @property pinAttemptManager Manager for tracking PIN attempts and lockouts, on a monotonic clock
 * @property rootDetector Detector for checking device root status
 * @property keyVault The key vault: the PIN is right when its KEK opens the vault
 * @property duressResponse What runs when a PIN turns out to be the duress PIN. Lazy: the login
 *   screen is built before any PIN, and the response reaches stores that need none (`PrePinInjectionGraphTest`)
 * @property presenceCheck The presence check, which an unlock confirms. Lazy for the same reason
 */
@Singleton
class SecurityRepositoryImpl
@Inject
constructor(
    private val userPreferences: UserPreferences,
    private val pinAttemptManager: PinAttemptManager,
    private val rootDetector: RootDetector,
    private val keyVault: KeyVault,
    private val duressResponse: Lazy<DuressResponse>,
    private val presenceCheck: Lazy<PresenceCheck>,
) : SecurityRepository {
    companion object {
        private val logger = Logger.taggedLogger<SecurityRepositoryImpl>()

        /** `lock.fail` reasons. */
        private const val LOCK_FAIL_LOCKED_OUT = 0
        private const val LOCK_FAIL_SYSTEM = 1
        private const val LOCK_FAIL_DEVICE_LOCKED = 2
    }

    /**
     * Serialises the PIN unlocks and changes: each one checks the lockout only after the one before
     * it has counted its attempt, so no guess is checked while an earlier one could still lock the
     * PIN out.
     */
    private val pinRecordMutex = Mutex()

    /**
     * Verifies the provided PIN against the stored PIN.
     *
     * This method handles:
     * - Checking for active lockouts
     * - Opening the key vault with the PIN: the AES-GCM tag of its PIN block is the check, and the
     *   data keys it holds are loaded into the key gate
     * - Recording failed attempts
     * - Enforcing lockout policies
     *
     * A vault or record that cannot be checked (a key is gone or the Keystore fails) is a
     * [FailureReason.SYSTEM_ERROR]: no unlock, and no failed attempt, since it says nothing about
     * the PIN. The record stays as it is. The same goes for an attempt that cannot be written to
     * disk: it is not counted, so the PIN is not checked either.
     *
     * @param pin The PIN to verify
     * @return [AuthenticationResult] indicating success, failure, or lockout status
     */
    override suspend fun verifyPin(pin: String): AuthenticationResult = PerformanceTracker.measureSuspend("SecurityRepo", "verifyPin") {
        withContext(Dispatchers.IO) {
            pinRecordMutex.withLock { verifyPinLocked(pin) }
        }
    }

    private suspend fun verifyPinLocked(pin: String): AuthenticationResult {
        logger.d("Attempting PIN verification")

        val status = pinAttemptManager.getAttemptStatus()

        if (status.isLockedOut) {
            logger.security("PIN verification blocked - locked out for ${status.remainingLockoutSeconds} seconds")
            DiagLog.event(DiagCode.LOCK_FAIL, DiagKey.REASON to LOCK_FAIL_LOCKED_OUT)
            return AuthenticationResult.LockedOut(status.remainingLockoutSeconds)
        }

        // The attempt is counted and on disk before the vault is asked, so a process killed
        // during the check has still used it. One that cannot be written is not made at all
        val before = pinAttemptManager.reserveAttempt()
        if (before == null) {
            logger.security("PIN verification could not run - the attempt could not be recorded")
            DiagLog.event(DiagCode.LOCK_FAIL, DiagKey.REASON to LOCK_FAIL_SYSTEM)
            return AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR)
        }
        // The vault answer and what follows it are one unit: a caller cancelled once the vault is
        // destroyed would have the answer discarded and the erase never run
        return withContext(NonCancellable) {
            val unlock =
                try {
                    keyVault.unlockWithPin(pin)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    pinAttemptManager.refundAttempt(before)
                    throw e
                }

            when (unlock) {
                KeyVault.Unlock.Duress -> {
                    // The attempt stays counted, neither refunded nor reset, and nothing is logged
                    respondToDuress()
                    AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS)
                }

                KeyVault.Unlock.Opened -> {
                    pinAttemptManager.resetFailedAttempts()
                    // Past its deadline the presence check erases instead: the unlock fails like a duress PIN
                    if (presenceCheck.get().confirm()) {
                        AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS)
                    } else {
                        logger.d("PIN verification successful")
                        DiagLog.event(DiagCode.LOCK_UNLOCK, DiagKey.OK to 1)
                        AuthenticationResult.Success
                    }
                }

                KeyVault.Unlock.Mismatch -> {
                    // Failure - the attempt is already counted
                    val newStatus = pinAttemptManager.getAttemptStatus()

                    logger.d("PIN verification failed - attempt ${newStatus.failedAttempts}")
                    DiagLog.event(DiagCode.LOCK_UNLOCK, DiagKey.OK to 0)

                    if (newStatus.isLockedOut) {
                        AuthenticationResult.LockedOut(newStatus.remainingLockoutSeconds)
                    } else {
                        AuthenticationResult.Failure(FailureReason.INVALID_CREDENTIALS)
                    }
                }

                KeyVault.Unlock.DeviceUnlockNeeded -> {
                    // Says nothing about the PIN: the attempt is given back
                    pinAttemptManager.refundAttempt(before)
                    DiagLog.event(DiagCode.LOCK_FAIL, DiagKey.REASON to LOCK_FAIL_DEVICE_LOCKED)
                    AuthenticationResult.Failure(FailureReason.DEVICE_UNLOCK_NEEDED)
                }

                KeyVault.Unlock.Unverifiable, KeyVault.Unlock.OperationExpired, KeyVault.Unlock.NotAuthenticated -> {
                    // Says nothing about the PIN: the attempt is given back
                    pinAttemptManager.refundAttempt(before)
                    logger.security("PIN verification could not run")
                    DiagLog.event(DiagCode.LOCK_FAIL, DiagKey.REASON to LOCK_FAIL_SYSTEM)
                    AuthenticationResult.Failure(FailureReason.SYSTEM_ERROR)
                }
            }
        }
    }

    /**
     * Erases the app: the vault is already destroyed when this runs. Callers run it under
     * [NonCancellable]; a failure is not logged, since nothing says a duress PIN was typed.
     */
    private suspend fun respondToDuress() {
        try {
            duressResponse.get().run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The vault is gone whatever failed; the next start finishes the erase
        }
    }

    /**
     * Updates the user's PIN after verifying the current PIN.
     *
     * The current PIN is checked by opening the vault with it, and the same keys are re-wrapped
     * under the new PIN (`KeyVault.rewrapPin`); the stored record stays the vault marker. A wrong
     * current PIN counts as a failed attempt, with the same lockout as the login, and a locked-out
     * attempt is refused before the vault is touched; a right one resets the attempts. The new
     * vault has no duress PIN, whatever the old one had. A duress PIN typed as the current PIN
     * erases the app and answers [PinChange.INCORRECT_CURRENT].
     *
     * @param currentPin The current PIN for verification
     * @param newPin The new PIN to set
     * @return what changed; [PinChange.INCORRECT_CURRENT] when the current PIN is wrong or the
     *   attempts are locked out
     * @throws GeneralSecurityException when the vault cannot be checked (a key is gone or the
     *   Keystore fails) or the attempt cannot be written to disk; the vault is left as it is
     */
    override suspend fun updatePin(
        currentPin: String,
        newPin: String,
    ): PinChange = withContext(Dispatchers.IO) {
        pinRecordMutex.withLock {
            if (pinAttemptManager.getAttemptStatus().isLockedOut) {
                logger.security("PIN change blocked - locked out")
                return@withLock PinChange.INCORRECT_CURRENT
            }
            // Counted and on disk before the vault is asked, as in verifyPinLocked
            val before =
                pinAttemptManager.reserveAttempt()
                    ?: throw GeneralSecurityException("The PIN attempt could not be recorded")
            // The vault answer and what follows it are one unit, as in verifyPinLocked
            withContext(NonCancellable) {
                val rewrap =
                    try {
                        keyVault.rewrapPin(currentPin, newPin)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pinAttemptManager.refundAttempt(before)
                        throw e
                    }
                when (rewrap) {
                    is KeyVault.Rewrap.Done -> {
                        pinAttemptManager.resetFailedAttempts()
                        DiagLog.event(DiagCode.LOCK_SET)
                        if (rewrap.duressCleared) PinChange.CHANGED_DURESS_PIN_CLEARED else PinChange.CHANGED
                    }

                    KeyVault.Rewrap.WrongPin -> {
                        logger.security("PIN change refused - wrong current PIN")
                        PinChange.INCORRECT_CURRENT
                    }

                    KeyVault.Rewrap.Duress -> {
                        respondToDuress()
                        PinChange.INCORRECT_CURRENT
                    }
                }
            }
        }
    }

    override suspend fun isDuressPinSet(): Boolean = keyVault.duressPinSet()

    override suspend fun isDuressPinDropped(): Boolean = keyVault.duressPinDropped()

    override suspend fun acknowledgeDuressPinDropped() = keyVault.acknowledgeDuressPinDropped()

    override suspend fun setDuressPin(
        currentPin: String,
        duressPin: String,
    ): DuressPinChange = changeDuressPin("set") { keyVault.setDuressPin(currentPin, duressPin) }

    override suspend fun clearDuressPin(currentPin: String): DuressPinChange = changeDuressPin("clear") { keyVault.clearDuressPin(currentPin) }

    /**
     * Runs a change of the duress slot with the skeleton of [updatePin]: the lockout is checked
     * before the vault, the attempt is on disk before the vault is asked, a vault that cannot be
     * checked gives it back, and a right current PIN resets the attempts. The log lines name no
     * duress PIN: [what] is only "set" or "clear".
     */
    private suspend fun changeDuressPin(what: String, change: suspend () -> KeyVault.DuressChange): DuressPinChange = withContext(Dispatchers.IO) {
        pinRecordMutex.withLock {
            if (pinAttemptManager.getAttemptStatus().isLockedOut) {
                logger.security("Duress PIN $what blocked - locked out")
                return@withLock DuressPinChange.INCORRECT_CURRENT
            }
            val before =
                pinAttemptManager.reserveAttempt()
                    ?: throw GeneralSecurityException("The PIN attempt could not be recorded")
            // The vault answer and what follows it are one unit, as in verifyPinLocked
            withContext(NonCancellable) {
                val result =
                    try {
                        change()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        pinAttemptManager.refundAttempt(before)
                        throw e
                    }
                when (result) {
                    KeyVault.DuressChange.Done -> {
                        pinAttemptManager.resetFailedAttempts()
                        DuressPinChange.DONE
                    }

                    KeyVault.DuressChange.WrongPin -> {
                        logger.security("Duress PIN $what refused - wrong current PIN")
                        DuressPinChange.INCORRECT_CURRENT
                    }

                    KeyVault.DuressChange.Duress -> {
                        respondToDuress()
                        DuressPinChange.INCORRECT_CURRENT
                    }

                    // The current PIN was right; only the duress PIN is refused
                    KeyVault.DuressChange.SameAsPin -> {
                        pinAttemptManager.resetFailedAttempts()
                        DuressPinChange.SAME_AS_PIN
                    }

                    KeyVault.DuressChange.InvalidPin -> {
                        pinAttemptManager.resetFailedAttempts()
                        DuressPinChange.INVALID
                    }
                }
            }
        }
    }

    /**
     * Enables or disables biometric authentication.
     *
     * @param enabled `true` to enable biometrics, `false` to disable
     */
    override suspend fun setBiometricsEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            userPreferences.saveBiometricsEnabled(enabled)
        }
    }

    /**
     * Checks device integrity to detect if the device is rooted.
     *
     * @return `true` if device integrity is intact, `false` if device is rooted
     */
    override suspend fun checkDeviceIntegrity(): Boolean = PerformanceTracker.measureSuspend("SecurityRepo", "checkDeviceIntegrity") {
        withContext(Dispatchers.IO) {
            val result = rootDetector.isDeviceRooted()
            if (result.isRooted) {
                logger.security("Device integrity check failed - rooted device detected")
                logger.w("Root detection confidence: ${result.confidence}")
            } else {
                logger.d("Device integrity check passed")
            }
            !result.isRooted
        }
    }

    override fun getPinAttemptInfo(): Flow<PinAttemptInfo> = pinAttemptManager.attemptStatus.map { status ->
        PinAttemptInfo(
            failedAttempts = status.failedAttempts,
            remainingAttempts = status.remainingAttempts,
            isLockedOut = status.isLockedOut,
            remainingLockoutSeconds = status.remainingLockoutSeconds,
        )
    }

    override suspend fun clearExpiredLockout() {
        withContext(Dispatchers.IO) {
            pinAttemptManager.clearExpiredLockout()
        }
    }

    /**
     * Reads the user's app-lock timeout, falling back to the shipped default.
     *
     * Not suspending: see the interface doc and `GetAppLockTimeoutUseCase`. The underlying
     * SharedPreferences map is already resident in memory, so this is a decrypt of one long
     * rather than a disk hit.
     */
    override fun getAppLockTimeoutMs(): Long = userPreferences.getAppLockTimeoutMs(userPreferences.appLockTimeoutDefaultMs)

    override suspend fun setAppLockTimeoutMs(timeoutMs: Long) {
        withContext(Dispatchers.IO) {
            userPreferences.saveAppLockTimeoutMs(timeoutMs)
        }
    }
}
