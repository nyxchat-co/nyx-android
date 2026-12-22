package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyStore
import java.security.KeyStoreException

/**
 * Pins that [AndroidPushKeystore] opens nothing, rather than throwing, when the Keystore itself
 * fails (`docs/protocols/push.md`, "The push"): a wake whose key cannot be read is a wake that does not
 * open, so the other alias is still tried, and one that opens under neither posts "New message" and
 * registers a fresh key. Robolectric has no AndroidKeyStore provider, so loading the Keystore throws
 * here, as a Keystore daemon that fails does on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AndroidPushKeystoreTest {

    @Test
    fun `should open nothing when the Keystore cannot be loaded`() {
        // Given - the precondition: without it this test proves nothing
        assertThrows(KeyStoreException::class.java) { KeyStore.getInstance("AndroidKeyStore") }
        val keystore = AndroidPushKeystore()

        // When - both aliases, twice, since a failed load is tried again on the next call
        val opened = listOf(DevicePushKeySlot.A, DevicePushKeySlot.B, DevicePushKeySlot.A).map { slot ->
            keystore.openWithDeviceKey(slot.alias, ByteArray(12), ByteArray(34), WakePayload.AAD)
        }

        // Then
        opened.forEach { assertNull(it) }
    }
}
