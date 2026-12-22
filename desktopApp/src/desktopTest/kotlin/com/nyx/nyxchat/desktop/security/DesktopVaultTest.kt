package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.data.crypto.KeyVault
import com.nyx.nyxchat.data.crypto.KeyVaultFile
import com.nyx.nyxchat.data.crypto.PinKek
import com.nyx.nyxchat.data.crypto.VaultHeader
import com.nyx.nyxchat.desktop.ports.PresenceOff
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.crypto.Argon2Kdf
import com.nyx.nyxchat.domain.crypto.Argon2Params
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The key vault over the desktop key and a store the test holds: what the OS stores must decide whether the vault opens. */
class DesktopVaultTest {
    private lateinit var dirs: DesktopAppDirs
    private val store = FakeDeviceSecretStore()

    private val fastArgon2 = object : Argon2Kdf {
        override suspend fun derive(secret: ByteArray, salt: ByteArray, params: Argon2Params): ByteArray = MessageDigest.getInstance("SHA-256").run {
            update(secret)
            update(salt)
            digest()
        }
    }

    @BeforeTest
    fun setUp() {
        dirs = DesktopAppDirs(Files.createTempDirectory("nyx-vault").toFile())
    }

    @AfterTest
    fun tearDown() {
        dirs.root.deleteRecursively()
    }

    private fun vault(store: DeviceSecretStore = this.store, gate: KeyGate = KeyGate()): KeyVault {
        val key = DesktopPinMacKey(store)
        return KeyVault(DesktopVaultStorage(dirs), PinKek(fastArgon2, key, key), NoBiometricKeyWrap(), gate, Dispatchers.Unconfined, PresenceOff())
    }

    private fun headerFlags(): Int = KeyVaultFile.decode(File(dirs.root, KeyVault.FILE_NAME).readBytes()).header.flags

    @Test
    fun `setup makes the device key, and the PIN opens the vault again`() = runBlocking {
        vault().protect(PIN)

        assertTrue(store.holdsSecret)
        assertEquals(KeyVault.Unlock.Opened, vault().unlockWithPin(PIN))
        assertEquals(KeyVault.Unlock.Mismatch, vault().unlockWithPin("654321"))
    }

    @Test
    fun `a vault copied without the device key does not open`() = runBlocking {
        vault().protect(PIN)

        assertEquals(KeyVault.Unlock.Unverifiable, vault(FakeDeviceSecretStore()).unlockWithPin(PIN))
    }

    @Test
    fun `deleting the device key makes the vault unopenable, even for the right PIN`() = runBlocking {
        val vault = vault().also { it.protect(PIN) }

        DesktopPinMacKey(store).delete()

        assertEquals(KeyVault.Unlock.Unverifiable, vault.unlockWithPin(PIN))
        assertFalse(store.holdsSecret)
    }

    @Test
    fun `the duress PIN deletes the device key and the vault`() = runBlocking {
        val vault = vault().also { it.protect(PIN) }
        vault.setDuressPin(PIN, DURESS_PIN)

        assertEquals(KeyVault.Unlock.Duress, vault.unlockWithPin(DURESS_PIN))

        assertFalse(store.holdsSecret)
        assertFalse(File(dirs.root, KeyVault.FILE_NAME).exists())
    }

    @Test
    fun `with no OS store the header says so, and the PIN alone opens the vault`() = runBlocking {
        val none = FakeDeviceSecretStore(available = false)

        vault(none).protect(PIN)

        assertTrue(headerFlags() and VaultHeader.FLAG_NO_DEVICE_KEY != 0)
        assertEquals(0, none.writes)
        assertEquals(KeyVault.Unlock.Opened, vault(none).unlockWithPin(PIN))
        assertEquals(KeyVault.Unlock.Mismatch, vault(none).unlockWithPin("654321"))
    }

    @Test
    fun `with an OS store the header carries no such flag`() = runBlocking {
        vault().protect(PIN)

        assertEquals(0, headerFlags() and VaultHeader.FLAG_NO_DEVICE_KEY)
    }

    @Test
    fun `a vault made without a store stays so when a keyring appears, also through a PIN change`() = runBlocking {
        val none = FakeDeviceSecretStore(available = false)
        vault(none).protect(PIN)
        val keyring = FakeDeviceSecretStore()

        assertEquals(KeyVault.Rewrap.Done(duressCleared = false), vault(keyring).rewrapPin(PIN, NEW_PIN))

        assertTrue(headerFlags() and VaultHeader.FLAG_NO_DEVICE_KEY != 0)
        assertEquals(0, keyring.writes)
        assertEquals(KeyVault.Unlock.Opened, vault(none).unlockWithPin(NEW_PIN))
        assertEquals(KeyVault.Unlock.Opened, vault(keyring).unlockWithPin(NEW_PIN))
    }

    @Test
    fun `a first PIN set again with a keyring that appeared keeps the mode of the file`() = runBlocking {
        vault(FakeDeviceSecretStore(available = false)).protect(PIN)

        vault().protect(NEW_PIN)

        assertTrue(headerFlags() and VaultHeader.FLAG_NO_DEVICE_KEY != 0)
        assertFalse(store.holdsSecret)
    }

    @Test
    fun `a device-bound vault is not rewritten as PIN-only when the keyring is missing at launch`() = runBlocking {
        vault().protect(PIN)
        val before = File(dirs.root, KeyVault.FILE_NAME).readBytes()

        assertFailsWith<GeneralSecurityException> { vault(FakeDeviceSecretStore(available = false)).rewrapPin(PIN, NEW_PIN) }

        assertContentEquals(before, File(dirs.root, KeyVault.FILE_NAME).readBytes())
        assertEquals(0, headerFlags() and VaultHeader.FLAG_NO_DEVICE_KEY)
        assertEquals(KeyVault.Unlock.Opened, vault().unlockWithPin(PIN))
    }

    private companion object {
        const val NEW_PIN = "135790"
        const val PIN = "123456"
        const val DURESS_PIN = "246810"
    }
}
