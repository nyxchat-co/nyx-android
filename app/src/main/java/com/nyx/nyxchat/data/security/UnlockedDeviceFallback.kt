package com.nyx.nyxchat.data.security

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.KeyStoreException
import android.security.keystore.UserNotAuthenticatedException
import java.security.InvalidKeyException
import java.security.ProviderException

/** What one failure of a key bound to an unlocked device means; see [bindingVerdict]. */
internal enum class BindingVerdict {
    /** Not the binding's refusal, or the device is locked: the failure stands. */
    RETHROW,

    /** The first refusal: wait for the unlock to reach the Keystore and try the same key once more. */
    RETRY,

    /** The second refusal in a row on an unlocked device: [UnlockedDeviceBindingRefusedException]. */
    REFUSED,
}

/**
 * What failure [e] of a key bound to an unlocked device means, on [strike] 1 or 2. keystore2
 * answers the missing super key with `LOCKED`: a [ProviderException] from key generation whose
 * Keystore cause has the public code [KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED]
 * ([keystoreCode], readable on API 33+ only), or a [UserNotAuthenticatedException] from `Mac.init`
 * or `Cipher.init`, which carries no code and is read on API 28-32 as well. From Android 15 on it
 * keeps the lock state itself and answers `DEVICE_LOCKED`, which `init` throws as an
 * `InvalidKeyException` with that same code; a fingerprint unlock under a window over the lock
 * screen can leave that state locked. A key with no user
 * authentication gets that exception from the binding alone; for the biometric key, whose per-use
 * authentication is checked after `init`, the same holds at `init`. A refusal the Keystore had not
 * caught up on (the device unlocked a moment ago) passes on the retry, so only a second one counts.
 */
internal fun bindingVerdict(e: Exception, keystoreCode: Int?, deviceUnlocked: Boolean, strike: Int): BindingVerdict {
    val refusal = e is UserNotAuthenticatedException || e.cause is UserNotAuthenticatedException || keystoreCode == KeyStoreException.ERROR_USER_AUTHENTICATION_REQUIRED
    return when {
        !refusal || !deviceUnlocked -> BindingVerdict.RETHROW
        strike == 1 -> BindingVerdict.RETRY
        else -> BindingVerdict.REFUSED
    }
}

/**
 * Runs [op] on a key bound to an unlocked device. A first refusal of the binding is tried once
 * more after [settle]; a second one is thrown as [UnlockedDeviceBindingRefusedException], or as
 * [KeystoreLockStateStaleException] where it came as `DEVICE_LOCKED`. Any other failure is thrown as it is.
 */
internal fun <T> withBindingRetry(deviceUnlocked: () -> Boolean, settle: () -> Unit, op: () -> T): T {
    try {
        return op()
    } catch (e: Exception) {
        if (bindingVerdict(e, keystoreErrorCode(e), deviceUnlocked(), strike = 1) != BindingVerdict.RETRY) throw e
    }
    settle()
    try {
        return op()
    } catch (e: Exception) {
        if (bindingVerdict(e, keystoreErrorCode(e), deviceUnlocked(), strike = 2) != BindingVerdict.REFUSED) throw e
        throw if (e is InvalidKeyException && keystoreErrorCode(e) != null) KeystoreLockStateStaleException(e) else UnlockedDeviceBindingRefusedException(e)
    }
}

/** How long a refused key waits for the device's unlock to reach the Keystore before its one retry. */
internal const val BINDING_SETTLE_MILLIS = 400L

internal fun settleForKeystore() = Thread.sleep(BINDING_SETTLE_MILLIS)

/** The Keystore's public error code under [e], or null below API 33 or when the cause is not a Keystore error. */
internal fun keystoreErrorCode(e: Throwable): Int? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) (e.cause as? KeyStoreException)?.numericErrorCode else null

/** True when the system says the device is unlocked now; a system that cannot answer reads as locked. */
internal fun Context.deviceUnlocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false

/** Deletes each of [aliases] that [keyStore] holds, every one tried whatever the others do; the first failure is thrown at the end. */
internal fun deleteEach(keyStore: java.security.KeyStore, aliases: List<String>) {
    var failure: Exception? = null
    for (alias in aliases) {
        try {
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        } catch (e: Exception) {
            if (failure == null) failure = e
        }
    }
    failure?.let { throw it }
}
