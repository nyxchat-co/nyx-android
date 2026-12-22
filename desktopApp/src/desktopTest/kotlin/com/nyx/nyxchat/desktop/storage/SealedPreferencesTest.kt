package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.desktop.security.DesktopPinMacKey
import com.nyx.nyxchat.desktop.security.FakeDeviceSecretStore
import com.nyx.nyxchat.desktop.security.NoDeviceSecretStore
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SealedPreferencesTest {
    private val directory = Files.createTempDirectory("nyx-sealed").toFile()
    private val file = File(directory, "user_prefs.enc")

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun `with no OS store the preferences still start and survive a restart`() {
        val key = DesktopPinMacKey(NoDeviceSecretStore)

        assertEquals(true, sealedPreferences(file, key).edit().putBoolean("done", true).commit())

        assertEquals(true, sealedPreferences(file, DesktopPinMacKey(NoDeviceSecretStore)).getBoolean("done", false))
    }

    @Test
    fun `with an OS store the key comes from the store and the store is written once`() {
        val store = FakeDeviceSecretStore()
        sealedPreferences(file, DesktopPinMacKey(store)).edit().putString("a", "b").commit()

        assertEquals(1, store.writes)
        assertEquals("b", sealedPreferences(file, DesktopPinMacKey(store)).getString("a", null))
    }

    @Test
    fun `a file made without a store stays without one when a keyring appears later`() {
        sealedPreferences(file, DesktopPinMacKey(NoDeviceSecretStore)).edit().putString("a", "b").commit()
        val keyring = FakeDeviceSecretStore()

        val later = sealedPreferences(file, DesktopPinMacKey(keyring))

        assertEquals("b", later.getString("a", null))
        assertEquals(true, later.edit().putString("a", "c").commit())
        assertEquals("c", sealedPreferences(file, DesktopPinMacKey(NoDeviceSecretStore)).getString("a", null))
        assertEquals(0, keyring.writes)
        assertFalse(keyring.holdsSecret)
    }

    @Test
    fun `a device-bound file fails closed when the keyring is missing at launch, and is left as it was`() {
        sealedPreferences(file, DesktopPinMacKey(FakeDeviceSecretStore())).edit().putString("a", "b").commit()
        val before = file.readBytes()
        var notices = 0
        val missing = sealedPreferences(file, DesktopPinMacKey(FakeDeviceSecretStore(available = false))) { notices++ }

        assertFailsWith<KeyStoreUnavailableException> { missing.getString("a", null) }
        assertFailsWith<KeyStoreUnavailableException> { missing.edit().putString("a", "c").apply() }
        assertEquals(false, missing.edit().putString("a", "c").commit())

        assertContentEquals(before, file.readBytes())
        assertTrue(notices > 0)
    }

    @Test
    fun `a device-bound file opens again when the keyring is back`() {
        val keyring = FakeDeviceSecretStore()
        sealedPreferences(file, DesktopPinMacKey(keyring)).edit().putString("a", "b").commit()
        assertFailsWith<KeyStoreUnavailableException> { sealedPreferences(file, DesktopPinMacKey(FakeDeviceSecretStore(available = false))).getString("a", null) }

        assertEquals("b", sealedPreferences(file, DesktopPinMacKey(keyring)).getString("a", null))
    }
}
