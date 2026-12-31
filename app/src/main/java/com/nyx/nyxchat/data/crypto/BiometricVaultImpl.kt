package com.nyx.nyxchat.data.crypto

import android.os.Build
import android.security.KeyStoreException
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.BiometricCipher
import com.nyx.nyxchat.data.security.BiometricKeyWrap
import com.nyx.nyxchat.data.security.KeystoreLockStateStaleException
import com.nyx.nyxchat.data.security.PinAttemptManager
import com.nyx.nyxchat.data.security.keystoreErrorCode
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.BiometricNotNowException
import com.nyx.nyxchat.domain.auth.BiometricUnsupportedException
import com.nyx.nyxchat.domain.auth.BiometricVault
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.utils.logging.Logger
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.crypto.Cipher
import javax.inject.Inject
import javax.inject.Singleton

/** [BiometricVault] over the [KeyVault] and the Keystore's [BiometricKeyWrap]. */
@Singleton
class BiometricVaultImpl
@Inject
constructor(
    private val keyVault: KeyVault,
    private val wrap: BiometricKeyWrap,
    private val userPreferences: UserPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val presenceCheck: Lazy<PresenceCheck>,
    private val pinAttempts: PinAttemptManager,
) : BiometricVault {
    private companion object {
        val logger = Logger.taggedLogger<BiometricVaultImpl>()
        const val ENROL_REFUSALS_UNSUPPORTED = 2

        /** The move takes two PIN unlocks when nothing fails. */
        const val PIN_FIRST_UNLOCKS = 5
    }

    override suspend fun hasBlock(): Boolean = keyVault.hasBiometricBlock()

    override suspend fun pinComesFirst(): Boolean = keyVault.moveWaitsForPin() && userPreferences.pinFirstUnlocks() < PIN_FIRST_UNLOCKS

    override suspend fun onPinCameFirst() = userPreferences.setPinFirstUnlocks(userPreferences.pinFirstUnlocks() + 1)

    /** The PIN lockout covers the fingerprint too: while it runs, neither a prompt is prepared nor a vault opened. */
    override suspend fun prepareUnlock(): BiometricVault.UnlockCipher = withContext(ioDispatcher) {
        try {
            if (pinAttempts.isLockedOut()) return@withContext BiometricVault.UnlockCipher.Unavailable
            val iv = keyVault.biometricIv() ?: return@withContext BiometricVault.UnlockCipher.Unavailable
            when (val prepared = wrap.decryptCipher(iv)) {
                is BiometricCipher.Ready -> BiometricVault.UnlockCipher.Ready(prepared.cipher)
                BiometricCipher.Invalidated -> BiometricVault.UnlockCipher.Invalidated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logRefusal(e)
            BiometricVault.UnlockCipher.Unavailable
        }
    }

    /**
     * The type of the refusal, the types under it and the Keystore's code, never a message. A release build keeps none of the line
     * and takes a name from the throwable handed over, so that is the first platform one ([platformCause]).
     */
    private fun logRefusal(refusal: Exception) {
        val chain = causesOf(refusal)
        val types = chain.joinToString(" < ") { it.javaClass.simpleName }
        val code = chain.firstNotNullOfOrNull(::keystoreErrorCode) ?: "none"
        // A debug build would print the refusal's message and stack with it
        logger.w("Biometric unlock could not be prepared: $types, Keystore code $code", platformCause(refusal).takeUnless { BuildConfig.DEBUG })
    }

    override suspend fun unlock(cipher: Cipher): BiometricVault.UnlockResult = try {
        if (pinAttempts.isLockedOut()) {
            BiometricVault.UnlockResult.ERROR
        } else {
            when (keyVault.unlockWithBiometric(cipher)) {
                // Past the presence deadline the unlock erases instead, and fails
                KeyVault.Unlock.Opened -> if (presenceCheck.get().confirm()) BiometricVault.UnlockResult.ERROR else BiometricVault.UnlockResult.SUCCESS
                KeyVault.Unlock.Mismatch -> BiometricVault.UnlockResult.INVALIDATED
                KeyVault.Unlock.OperationExpired -> BiometricVault.UnlockResult.EXPIRED
                KeyVault.Unlock.NotAuthenticated -> BiometricVault.UnlockResult.NOT_AUTHENTICATED
                // Below API 33 the Keystore code cannot be read, so any failure may be an expired operation
                KeyVault.Unlock.Unverifiable ->
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) BiometricVault.UnlockResult.EXPIRED else BiometricVault.UnlockResult.ERROR
                // Never returned: the biometric path reads neither the duress slot nor the KEK key
                KeyVault.Unlock.Duress, KeyVault.Unlock.DeviceUnlockNeeded -> BiometricVault.UnlockResult.ERROR
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.security("Biometric unlock failed: ${e.javaClass.simpleName}")
        BiometricVault.UnlockResult.ERROR
    }

    override suspend fun prepareEnrol(): Cipher = withContext(ioDispatcher) {
        if (unsupportedOnThisBuild()) throw BiometricUnsupportedException()
        val rekey = userPreferences.isBiometricRekeyPending()
        if (rekey) keyVault.removeBiometricBlock()
        try {
            wrap.encryptCipher(preferStrongBox = !rekey)
        } catch (e: KeystoreLockStateStaleException) {
            throw BiometricNotNowException(e)
        }
    }

    /**
     * A cipher the prompt authorised that the Keystore still refuses as unauthenticated counts as a
     * refusal. The first makes the next enrolment use a key without StrongBox; the second in a row,
     * on that key, means this system build's biometric keys do not work, and enrolment stays off
     * until the build changes ([BiometricUnsupportedException]). Any other failure is thrown as it is.
     */
    override suspend fun enrol(cipher: Cipher) {
        try {
            keyVault.addBiometricBlock(cipher)
        } catch (e: Exception) {
            if (keystoreErrorCode(e) != KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED) throw e
            val refusals = userPreferences.biometricEnrolRefusals() + 1
            if (refusals < ENROL_REFUSALS_UNSUPPORTED) {
                logger.security("Keystore refused an authorised biometric enrolment; the next one uses a key without StrongBox")
                userPreferences.setBiometricEnrolRefusals(refusals)
                userPreferences.setBiometricRekeyPending(true)
                throw e
            }
            logger.security("Keystore refused an authorised biometric enrolment again; biometric unlock is off on this system build")
            userPreferences.setBiometricEnrolRefusals(0)
            userPreferences.setBiometricUnsupportedBuild(Build.FINGERPRINT)
            throw BiometricUnsupportedException(e)
        }
        userPreferences.setBiometricEnrolRefusals(0)
        userPreferences.setBiometricRekeyPending(false)
    }

    override suspend fun unsupportedOnThisBuild(): Boolean = userPreferences.biometricUnsupportedBuild() == Build.FINGERPRINT

    override suspend fun scheduleRekeyWithoutStrongBox() = userPreferences.setBiometricRekeyPending(true)

    override suspend fun removeBlock() = keyVault.removeBiometricBlock()
}

private const val REFUSAL_CAUSES = 3

private fun causesOf(refusal: Throwable): List<Throwable> = generateSequence(refusal) { it.cause }.take(REFUSAL_CAUSES).toList()

/** The first platform type of the chain, which a release build may name; one of our own it calls only a failure. */
internal fun platformCause(refusal: Throwable): Throwable = causesOf(refusal).firstOrNull(Logger::isPlatformType) ?: refusal

@Module
@InstallIn(SingletonComponent::class)
abstract class BiometricVaultModule {
    @Binds
    abstract fun bindBiometricVault(impl: BiometricVaultImpl): BiometricVault
}
