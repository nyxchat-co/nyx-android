package com.nyx.nyxchat.data.crypto

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nyx.nyxchat.data.security.AndroidBiometricKeyWrap
import com.nyx.nyxchat.data.security.AndroidKeystorePinMacKey
import com.nyx.nyxchat.data.security.deviceUnlocked
import com.nyx.nyxchat.domain.auth.KeyGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest

/**
 * The vault's move between its two KEK keys against the real Keystore, one step per run: a script
 * runs them one by one, each in a new process, and sets the device up in between. Skipped without
 * `-e vaultMove true`, since a step alone means nothing.
 *
 * The vault and the keys are this test's own. `-e expectUnbound true|false` says under which key the
 * vault must be after the step, `-e aliases bound,unbound` which of the two keys must then exist;
 * `screenLock` and `deviceLocked` say what the device must be before it,
 * and `sdk` runs the move of that Android version on another one.
 */
@RunWith(AndroidJUnit4::class)
class KeyVaultMoveDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val arguments = InstrumentationRegistry.getArguments()
    private val dir = File(context.noBackupFilesDir, "vault-move")
    private val vaultFile = File(dir, KeyVault.FILE_NAME)
    private val keysDigest = File(dir, "keys.sha256")
    private val gate = KeyGate()

    /** The vault as the app builds it; [sdk] is the Android version its bound key takes itself to run on. */
    private fun vault(sdk: Int = arguments.getString("sdk")?.toInt() ?: Build.VERSION.SDK_INT) = KeyVault(
        vaultFile = vaultFile,
        strayStores = { emptyList() },
        pinKek = PinKek(
            NaviaArgon2Kdf(Dispatchers.IO),
            AndroidKeystorePinMacKey(BOUND_ALIAS, deviceUnlocked = context::deviceUnlocked, sdk = sdk),
            AndroidKeystorePinMacKey(UNBOUND_ALIAS, bindToUnlockedDevice = false),
        ),
        biometricKeyWrap = AndroidBiometricKeyWrap(BIO_ALIAS),
        keyGate = gate,
        ioDispatcher = Dispatchers.IO,
        syncDirectory = AndroidVaultStorage(context)::syncDirectory,
    )

    private fun digestOfHeldKeys(): ByteArray = MessageDigest.getInstance("SHA-256").digest(gate.snapshot().toBlock())

    private fun create(vault: KeyVault) = runBlocking {
        dir.deleteRecursively()
        dir.mkdirs()
        vault.create(PIN)
        vault.commit()
        FileOutputStream(keysDigest).use {
            it.write(digestOfHeldKeys())
            it.fd.sync()
        }
    }

    private fun checkKey() {
        arguments.getString("expectUnbound")?.let {
            assertEquals("the vault is under the unbound key", it.toBoolean(), KeyVaultFile.decode(vaultFile.readBytes()).header.kekUnbound)
        }
        arguments.getString("aliases")?.let { expected ->
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val found = mapOf("bound" to BOUND_ALIAS, "unbound" to UNBOUND_ALIAS).filterValues(keyStore::containsAlias).keys
            assertEquals("the keys that exist", expected.split(',').toSet() - "none", found)
        }
    }

    @Before
    fun onlyFromTheScript() {
        assumeTrue(arguments.getString("vaultMove") == "true")
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        arguments.getString("screenLock")?.let { assertEquals("a screen lock is set", it.toBoolean(), keyguard.isDeviceSecure) }
        arguments.getString("deviceLocked")?.let { assertEquals("the device is locked", it.toBoolean(), keyguard.isDeviceLocked) }
    }

    /** A vault under the bound key on any version, as builds before the move made it. */
    @Test
    fun create_bound() {
        create(vault(sdk = Build.VERSION_CODES.VANILLA_ICE_CREAM))
        checkKey()
    }

    @Test
    fun create_bound_with_duress_pin() {
        val vault = vault(sdk = Build.VERSION_CODES.VANILLA_ICE_CREAM)
        create(vault)
        assertEquals(KeyVault.DuressChange.Done, runBlocking { vault.setDuressPin(PIN, DURESS_PIN) })
    }

    @Test
    fun create_as_the_app_does() {
        create(vault())
        checkKey()
    }

    @Test
    fun unlock() {
        assertEquals(KeyVault.Unlock.Opened, runBlocking { vault().unlockWithPin(PIN) })
        assertArrayEquals(keysDigest.readBytes(), digestOfHeldKeys())
        checkKey()
    }

    @Test
    fun destroy() {
        runBlocking { vault().destroy() }
        assertEquals("a wiped vault leaves no file", listOf(keysDigest.name), dir.list()!!.toList())
        checkKey()
    }

    @Test
    fun does_not_unlock() {
        assertNotEquals(KeyVault.Unlock.Opened, runBlocking { vault().unlockWithPin(PIN) })
    }

    @Test
    fun duress_pin_is_off_and_said_until_acknowledged() = runBlocking {
        val vault = vault()
        assertEquals(KeyVault.Unlock.Mismatch, vault.unlockWithPin(DURESS_PIN))
        assertEquals(KeyVault.Unlock.Opened, vault.unlockWithPin(PIN))
        assertTrue(vault.duressPinDropped())
        vault.acknowledgeDuressPinDropped()
        assertEquals(false, vault.duressPinDropped())
    }

    private companion object {
        const val BOUND_ALIAS = "nyx_kek_mac_key_move_test"
        const val UNBOUND_ALIAS = "nyx_kek_mac_key_move_test_unbound"
        const val BIO_ALIAS = "nyx_bio_wrap_key_move_test"
        const val PIN = "123456"
        const val DURESS_PIN = "111222"
    }
}
