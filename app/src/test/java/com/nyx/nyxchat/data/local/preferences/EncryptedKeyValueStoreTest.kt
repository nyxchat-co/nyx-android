package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.data.crypto.KeyVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class EncryptedKeyValueStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val steps = mutableListOf<String>()

    /** Opens a store whose first [failures] tries fail. */
    private fun open(failures: Int, vault: Boolean): String {
        var tries = 0
        return openOrReset(
            open = {
                steps += "open"
                if (++tries <= failures) throw IOException("try $tries")
                "store"
            },
            vaultMayExist = { vault },
            reset = { steps += "reset" },
            wait = { steps += "wait $it" },
        )
    }

    @Test
    fun `a store that opens on a later try is not reset`() {
        assertEquals("store", open(failures = 2, vault = false))
        assertEquals(listOf("open", "wait 150", "open", "wait 500", "open"), steps)
    }

    @Test
    fun `a store that never opens is not reset while a vault may exist`() {
        assertEquals("try 3", assertThrows(IOException::class.java) { open(failures = 9, vault = true) }.message)
        assertEquals(listOf("open", "wait 150", "open", "wait 500", "open"), steps)
    }

    @Test
    fun `without a vault the store is reset once, and a failure after that is thrown`() {
        assertEquals("store", open(failures = 3, vault = false))
        assertEquals(listOf("reset", "open"), steps.takeLast(2))

        steps.clear()
        assertThrows(IOException::class.java) { open(failures = 9, vault = false) }
        assertEquals(1, steps.count { it == "reset" })
    }

    @Test
    fun `a vault may exist when it or its temp file is there, or when the file system does not answer`() {
        val directory = folder.newFolder()
        assertFalse(vaultMayExist(directory))

        listOf(KeyVault.FILE_NAME, "${KeyVault.FILE_NAME}.tmp").forEach { name ->
            val file = File(directory, name).apply { createNewFile() }
            assertTrue(name, vaultMayExist(directory))
            file.delete()
        }
        // A path through a file fails with another error than "no such file"
        assertTrue(vaultMayExist(folder.newFile()))
    }
}
