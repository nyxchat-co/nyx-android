package com.nyx.nyxchat.desktop.security

import com.sun.jna.Platform
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import org.junit.Assume.assumeTrue

/** DPAPI is only there on Windows; the CI job on a Windows runner runs this. */
class WindowsDpapiStoreTest {
    private lateinit var scratch: File

    @BeforeTest
    fun setUp() {
        assumeTrue(Platform.isWindows())
        scratch = Files.createTempDirectory("nyx-dpapi").toFile()
    }

    @AfterTest
    fun tearDown() {
        if (Platform.isWindows()) scratch.deleteRecursively()
    }

    private fun store() = WindowsDpapiStore(File(scratch, "key.dpapi"))

    @Test
    fun `the secret is sealed on disk, read back unchanged and deleted`() {
        val secret = ByteArray(32) { (it * 3).toByte() }
        assertNull(store().read())

        store().write(secret)

        assertNotEquals(secret.toList(), File(scratch, "key.dpapi").readBytes().toList())
        assertContentEquals(secret, store().read())

        store().delete()
        assertNull(store().read())
    }

    @Test
    fun `the MAC is stable, and deleting the blob ends it`() {
        val key = DesktopPinMacKey(store())
        val data = "argon2 output".toByteArray()

        val mac = key.macCreatingKey(data)
        assertContentEquals(mac, DesktopPinMacKey(store()).macWithExistingKey(data))

        key.delete()
        assertNull(DesktopPinMacKey(store()).macWithExistingKey(data))
    }
}
