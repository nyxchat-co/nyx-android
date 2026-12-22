package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EncryptedFileKeyValueStoreTest {
    private lateinit var directory: File
    private val keys = FixedKeys()

    @BeforeTest
    fun setUp() {
        directory = Files.createTempDirectory("nyx-prefs").toFile()
    }

    @AfterTest
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun store(name: String = "prefs.enc") = EncryptedFileKeyValueStore(File(directory, name), keys)

    @Test
    fun `every type comes back from a store opened again`() {
        store().edit().putString("s", "text é中").putBoolean("b", true).putInt("i", -3).putLong("l", 1L shl 40).commit()

        val reopened = store()

        assertEquals("text é中", reopened.getString("s", null))
        assertTrue(reopened.getBoolean("b", false))
        assertEquals(-3, reopened.getInt("i", 0))
        assertEquals(1L shl 40, reopened.getLong("l", 0))
        assertEquals(4, reopened.all.size)
    }

    @Test
    fun `a missing key reads as the default and a null string removes the key`() {
        val store = store()
        store.edit().putString("s", "x").apply()

        store.edit().putString("s", null).apply()

        assertFalse(store.contains("s"))
        assertEquals("fallback", store.getString("s", "fallback"))
        assertEquals(9L, store.getLong("none", 9L))
    }

    @Test
    fun `clear and remove take effect in the same batch in order`() {
        val store = store()
        store.edit().putInt("a", 1).putInt("b", 2).commit()

        store.edit().clear().putInt("c", 3).remove("c").putInt("d", 4).commit()

        assertEquals(setOf("d"), store().all.keys)
    }

    @Test
    fun `the file holds neither keys nor values in the clear`() {
        store().edit().putString("secret_key_name", "secret-value-text").commit()

        val bytes = File(directory, "prefs.enc").readBytes().toString(Charsets.ISO_8859_1)

        assertFalse("secret_key_name" in bytes)
        assertFalse("secret-value-text" in bytes)
    }

    @Test
    fun `a different key does not open the file`() {
        store().edit().putInt("a", 1).commit()
        keys.byte = 8

        assertFailsWith<GeneralSecurityException> { store().getInt("a", 0) }
    }

    @Test
    fun `a changed byte does not open the file`() {
        store().edit().putInt("a", 1).commit()
        val file = File(directory, "prefs.enc")
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })

        assertFailsWith<GeneralSecurityException> { store().contains("a") }
    }

    @Test
    fun `a file copied under another name does not open`() {
        store("one.enc").edit().putInt("a", 1).commit()
        File(directory, "one.enc").copyTo(File(directory, "two.enc"))

        assertFailsWith<GeneralSecurityException> { store("two.enc").contains("a") }
    }

    @Test
    fun `a failed commit leaves the stored values as they were`() {
        val store = store()
        store.edit().putInt("a", 1).commit()
        File(directory, "prefs.enc.tmp").mkdir()

        assertFalse(store.edit().putInt("a", 2).commit())

        assertEquals(1, store.getInt("a", 0))
        assertEquals(1, store().getInt("a", 0))
    }

    @Test
    fun `no temporary file is left after a write`() {
        store().edit().putInt("a", 1).commit()

        assertEquals(listOf("prefs.enc"), directory.list()!!.toList())
    }

    @Test
    fun `a missing file is an empty store`() {
        assertEquals(emptyMap(), store().all)
        assertNull(store().getString("a", null))
    }

    @Test
    fun `the PIN attempts survive a restart`() {
        val firstStore = store()
        val first = UserPreferences(firstStore)
        first.markSetupComplete()
        first.setPinAttemptInfo(com.nyx.nyxchat.data.security.PinAttemptManager.AttemptInfo(failedAttempts = 2, totalFailedAttempts = 5, bootCount = 1))
        firstStore.awaitWrites()

        val second = UserPreferences(store())

        assertTrue(second.isSetupComplete())
        assertEquals(2, second.currentPinAttemptInfo()!!.failedAttempts)
        assertEquals(5, second.currentPinAttemptInfo()!!.totalFailedAttempts)
    }

    @Test
    fun `apply returns before the write and the write lands`() {
        val store = store()

        store.edit().putInt("a", 1).apply()
        store.awaitWrites()

        assertEquals(1, store().getInt("a", 0))
    }

    @Test
    fun `the key is derived once per store, not on every write`() {
        var derived = 0
        val counting = object : SealKeys by keys {
            override fun key(deviceBound: Boolean, create: Boolean) = keys.key(deviceBound, create).also { derived++ }
        }
        val store = EncryptedFileKeyValueStore(File(directory, "prefs.enc"), counting)

        store.edit().putInt("a", 1).commit()
        store.edit().putInt("a", 2).commit()
        store.edit().putInt("a", 3).apply()
        store.awaitWrites()

        assertEquals(1, derived)
    }

    @Test
    fun `closing writes what apply had queued`() {
        val store = store()

        repeat(200) { store.edit().putInt("n", it).apply() }
        store.close()

        assertEquals(199, store().getInt("n", -1))
    }

    @Test
    fun `a closed store writes nothing after it closed`() {
        val file = File(directory, "prefs.enc")
        val store = store()
        store.edit().putInt("a", 1).commit()
        val before = file.readBytes()

        store.close()
        store.edit().putInt("a", 2).apply()

        assertFalse(store.edit().putInt("a", 3).commit())
        assertContentEquals(before, file.readBytes())
        file.delete()
        store.edit().putInt("a", 4).apply()
        assertFalse(file.exists())
    }

    @Test
    fun `a write running while the store closes leaves no file after the wipe`() {
        repeat(30) { round ->
            val file = File(directory, "race$round.enc")
            val store = store(file.name)
            val writing = Thread { repeat(200) { store.edit().putInt("n", it).commit() } }
            writing.start()

            store.close()
            file.delete()
            writing.join()

            assertFalse(file.exists())
            assertFalse(File(directory, file.name + ".tmp").exists())
        }
    }
}
