package com.nyx.nyxchat.desktop.security

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopPinMacKeyTest {
    private val store = FakeDeviceSecretStore()
    private val key = DesktopPinMacKey(store)
    private val data = "argon2 output".toByteArray()

    @Test
    fun `the first MAC makes a 32-byte key in the store, and every later MAC uses it`() {
        val first = key.macCreatingKey(data)

        assertEquals(1, store.writes)
        assertEquals(32, store.heldSecret()!!.size)
        assertContentEquals(first, key.macCreatingKey(data))
        assertContentEquals(first, key.macWithExistingKey(data))
        assertEquals(1, store.writes)
    }

    @Test
    fun `the MAC is HMAC-SHA256 under the stored key`() {
        val mac = key.macCreatingKey(data)

        val expected = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(store.heldSecret(), "HmacSHA256"))
            doFinal(data)
        }
        assertContentEquals(expected, mac)
    }

    @Test
    fun `another input gives another MAC`() {
        assertNotEquals(key.macCreatingKey(data).toList(), key.macCreatingKey("other".toByteArray()).toList())
    }

    @Test
    fun `a store with no key gives no MAC and makes none`() {
        assertNull(key.macWithExistingKey(data))
        assertEquals(0, store.writes)
    }

    @Test
    fun `after delete no MAC can be taken, and a new key is a different one`() {
        val before = key.macCreatingKey(data)

        key.delete()

        assertNull(key.macWithExistingKey(data))
        assertFalse(store.holdsSecret)
        assertNotEquals(before.toList(), key.macCreatingKey(data).toList())
    }

    @Test
    fun `delete with no key does nothing`() {
        key.delete()

        assertFalse(store.holdsSecret)
    }

    @Test
    fun `every copy of the key read from the store is zeroed after the MAC`() {
        key.macCreatingKey(data)
        key.macWithExistingKey(data)

        assertTrue(store.reads.isNotEmpty())
        assertTrue(store.reads.all { read -> read.all { it == 0.toByte() } })
    }

    @Test
    fun `a store that cannot hold the key fails the MAC`() {
        val refusing = object : DeviceSecretStore by FakeDeviceSecretStore() {
            override fun write(secret: ByteArray) = throw IllegalStateException("refused")
        }

        kotlin.test.assertFailsWith<IllegalStateException> { DesktopPinMacKey(refusing).macCreatingKey(data) }
    }

    @Test
    fun `the key is bound to the device when the store is there`() {
        assertTrue(key.deviceBound)
        assertFalse(DesktopPinMacKey(FakeDeviceSecretStore(available = false)).deviceBound)
        assertFalse(DesktopPinMacKey(NoDeviceSecretStore).deviceBound)
    }
}
