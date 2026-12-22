package com.nyx.nyxchat.data.crypto

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nyx.nyxchat.data.security.AndroidBiometricKeyWrap
import com.nyx.nyxchat.data.security.AndroidKeystorePinMacKey
import com.nyx.nyxchat.domain.auth.KeyGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * Timing probe, not a gate: how long a PIN unlock takes on this device, split into the Argon2id
 * derivation, the Keystore MAC and the whole unlock, at the cost the vault ships with. The budget
 * is 700 ms on a 2019 mid-range phone; over it, drop `t` to 2 (the cost is in the vault's header,
 * so no migration). The numbers go to logcat under `KeyVaultTiming`.
 *
 * Works on its own KEK key alias and a vault file in the cache directory.
 */
@RunWith(AndroidJUnit4::class)
class KeyVaultTimingProbeDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val dir = File(context.cacheDir, "timing-probe")
    private val argon2 = NaviaArgon2Kdf(Dispatchers.IO)
    private val macKey = AndroidKeystorePinMacKey(KEK_ALIAS)
    private val pinKek = PinKek(argon2, macKey)
    private val gate = KeyGate()
    private val vault = KeyVault(
        vaultFile = File(dir, KeyVault.FILE_NAME),
        strayStores = { emptyList() },
        pinKek = pinKek,
        biometricKeyWrap = AndroidBiometricKeyWrap(BIO_ALIAS),
        keyGate = gate,
        ioDispatcher = Dispatchers.IO,
    )

    @Before
    @After
    fun clean() {
        dir.deleteRecursively()
        if (keyStore.containsAlias(KEK_ALIAS)) keyStore.deleteEntry(KEK_ALIAS)
    }

    @Test
    fun logs_how_long_an_unlock_takes() = runBlocking {
        // Given
        dir.mkdirs()
        vault.create(PIN)
        gate.close()
        val params = pinKek.defaultParams()

        // When - the parts, then the whole, each a few times so the first call's warm-up shows apart
        val argonMs = timed { argon2.derive(PIN.toByteArray(), ByteArray(16) { 1 }, params).fill(0) }
        val macMs = timed { macKey.macWithExistingKey(ByteArray(32)) }
        val unlockMs = timed {
            assertEquals(KeyVault.Unlock.Opened, vault.unlockWithPin(PIN))
            gate.close()
        }

        // Then
        Log.i(TAG, "m=${params.memoryKib}KiB t=${params.iterations} p=${params.parallelism} argon2=${argonMs}ms mac=${macMs}ms unlock=${unlockMs}ms (budget 700 ms)")
    }

    /** The median of three runs, in milliseconds. */
    private suspend fun timed(block: suspend () -> Unit): Long = (1..3).map {
        val start = SystemClock.elapsedRealtime()
        block()
        SystemClock.elapsedRealtime() - start
    }.sorted()[1]

    private companion object {
        const val TAG = "KeyVaultTiming"
        const val KEK_ALIAS = "nyx_kek_mac_key_timing_test"
        const val BIO_ALIAS = "nyx_bio_wrap_key_timing_test"
        const val PIN = "123456"
    }
}
