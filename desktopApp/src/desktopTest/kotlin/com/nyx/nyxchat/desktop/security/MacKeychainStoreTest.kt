package com.nyx.nyxchat.desktop.security

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Assume.assumeTrue

/** The macOS store against a keychain file of its own, so the user's keychains are never read or written. */
class MacKeychainStoreTest {
    private interface Security : Library {
        fun SecKeychainCreate(path: String, passwordLength: Int, password: ByteArray, promptUser: Boolean, initialAccess: Pointer?, keychain: PointerByReference): Int

        fun SecKeychainDelete(keychain: Pointer): Int
    }

    private interface CoreFoundation : Library {
        fun CFRelease(value: Pointer)
    }

    private lateinit var scratch: File
    private lateinit var keychain: Pointer

    @BeforeTest
    fun setUp() {
        assumeTrue(Platform.isMac())
        scratch = Files.createTempDirectory("nyx-keychain").toFile()
        val created = PointerByReference()
        val password = UUID.randomUUID().toString().toByteArray()
        val status = Native.load("Security", Security::class.java).SecKeychainCreate(File(scratch, "test.keychain").path, password.size, password, false, null, created)
        assertEquals(0, status)
        keychain = created.value
    }

    @AfterTest
    fun tearDown() {
        if (!Platform.isMac()) return
        Native.load("Security", Security::class.java).SecKeychainDelete(keychain)
        Native.load("CoreFoundation", CoreFoundation::class.java).CFRelease(keychain)
        scratch.deleteRecursively()
    }

    private fun store(account: String = "kek-mac-key") = MacKeychainStore("chat.nyx.test.${scratch.name}", account, keychain)

    @Test
    fun `the secret is created, read back unchanged, replaced and deleted`() {
        val secret = ByteArray(32) { (it * 7).toByte() }
        assertNull(store().read())

        store().write(secret)
        assertContentEquals(secret, store().read())

        val other = ByteArray(32) { 9 }
        store().write(other)
        assertContentEquals(other, store().read())

        store().delete()
        assertNull(store().read())
    }

    @Test
    fun `delete with no item does nothing`() {
        store().delete()
    }

    @Test
    fun `two accounts hold two secrets`() {
        store("a").write(ByteArray(32) { 1 })
        store("b").write(ByteArray(32) { 2 })

        assertContentEquals(ByteArray(32) { 1 }, store("a").read())
        assertContentEquals(ByteArray(32) { 2 }, store("b").read())
    }

    @Test
    fun `the MAC is stable across reads, and deleting the item ends it`() {
        val key = DesktopPinMacKey(store())
        val data = "argon2 output".toByteArray()

        val mac = key.macCreatingKey(data)
        assertContentEquals(mac, DesktopPinMacKey(store()).macWithExistingKey(data))

        key.delete()
        assertNull(DesktopPinMacKey(store()).macWithExistingKey(data))
    }
}
