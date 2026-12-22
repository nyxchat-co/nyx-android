package com.nyx.nyxchat.data.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeviceWipeImplTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun dir(name: String, vararg files: String): File = tmp.newFolder(name).also { d ->
        files.forEach { path -> File(d, path).apply { parentFile.mkdirs() }.writeText("x") }
    }

    @Test
    fun `ends the whistle links and Tor, closes the stores, empties every directory, then erases the keystore, in that order`() = runTest {
        val steps = mutableListOf<String>()
        val files = dir("files", "navia.db", "navia.db-wal")
        val noBackup = dir("no_backup", "attachments/a.nyxb", "tmp/v.mp4")
        val databases = dir("databases", "nyx_encrypted.db", "nyx_encrypted.db-wal")
        val prefs = dir("shared_prefs", "user_prefs.xml")
        val wipe = DeviceWipeImpl(
            closeStores = { steps += "close" },
            directories = {
                steps += "delete"
                listOf(files, noBackup, databases, prefs)
            },
            eraseKeystore = { steps += "keystore" },
            ioDispatcher = Dispatchers.Unconfined,
            endLinks = { steps += "links" },
        )

        wipe.wipe()

        assertEquals(listOf("links", "close", "delete", "keystore"), steps)
        listOf(files, noBackup, databases, prefs).forEach { d ->
            assertTrue("${d.name} stays as an empty directory", d.isDirectory)
            assertEquals("${d.name} is empty", 0, d.listFiles()!!.size)
        }
    }

    @Test
    fun `ends the reminders before the stores close and the directories go`() = runTest {
        val steps = mutableListOf<String>()
        val wipe = DeviceWipeImpl(
            closeStores = { steps += "close" },
            directories = {
                steps += "delete"
                emptyList()
            },
            eraseKeystore = { steps += "keystore" },
            ioDispatcher = Dispatchers.Unconfined,
            endReminders = { steps += "reminders" },
        )

        wipe.wipe()

        assertEquals(listOf("reminders", "close", "delete", "keystore"), steps)
    }

    @Test
    fun `ends the wake stream and its state after the links and before the stores close`() = runTest {
        val steps = mutableListOf<String>()
        val wipe = DeviceWipeImpl(
            closeStores = { steps += "close" },
            directories = { emptyList() },
            eraseKeystore = { steps += "keystore" },
            ioDispatcher = Dispatchers.Unconfined,
            endLinks = { steps += "links" },
            endWake = { steps += "wake" },
        )

        wipe.wipe()

        assertEquals(listOf("links", "wake", "close", "keystore"), steps)
    }

    @Test
    fun `a store that fails to close does not stop the files and the keys going`() = runTest {
        val files = dir("files", "navia.db")
        var keystoreErased = false
        val wipe = DeviceWipeImpl(
            closeStores = { throw IllegalStateException("busy") },
            directories = { listOf(files) },
            eraseKeystore = { keystoreErased = true },
            ioDispatcher = Dispatchers.Unconfined,
        )

        wipe.wipe()

        assertFalse(File(files, "navia.db").exists())
        assertTrue(keystoreErased)
    }

    @Test
    fun `links that fail to end do not stop the files and the keys going`() = runTest {
        val files = dir("files", "navia.db")
        var keystoreErased = false
        var storesClosed = false
        val wipe = DeviceWipeImpl(
            closeStores = { storesClosed = true },
            directories = { listOf(files) },
            eraseKeystore = { keystoreErased = true },
            ioDispatcher = Dispatchers.Unconfined,
            endLinks = { throw IllegalStateException("tor is stuck") },
        )

        wipe.wipe()

        assertTrue(storesClosed)
        assertFalse(File(files, "navia.db").exists())
        assertTrue(keystoreErased)
    }

    @Test
    fun `a missing directory is skipped`() = runTest {
        val wipe = DeviceWipeImpl(
            closeStores = {},
            directories = { listOf(File(tmp.root, "never-created")) },
            eraseKeystore = {},
            ioDispatcher = Dispatchers.Unconfined,
        )

        wipe.wipe()
    }

    @Test
    fun `with the key gate closed the database is not built, and the files and keys still go`() = runTest {
        val files = dir("files", "navia.db", "navia.db-wal")
        val databases = dir("databases", "nyx_encrypted.db")
        var keystoreErased = false
        val neverBuilt = dagger.Lazy<com.nyx.nyxchat.data.local.database.AppDatabase> { error("built with the key gate closed") }
        val navia = dagger.Lazy<com.nyx.nyxchat.data.navia.NaviaManager> {
            org.mockito.kotlin.mock<com.nyx.nyxchat.data.navia.NaviaManager>() // never opened
        }
        val wipe = DeviceWipeImpl(
            closeStores = DeviceWipeImpl.closing(navia, neverBuilt, com.nyx.nyxchat.domain.auth.KeyGate()),
            directories = { listOf(files, databases) },
            eraseKeystore = { keystoreErased = true },
            ioDispatcher = Dispatchers.Unconfined,
        )

        wipe.wipe()

        assertEquals(0, files.listFiles()!!.size)
        assertEquals(0, databases.listFiles()!!.size)
        assertTrue(keystoreErased)
    }

    @Test
    fun `a store that is not open is not opened just to be closed`() = runTest {
        val navia = org.mockito.kotlin.mock<com.nyx.nyxchat.data.navia.NaviaManager>()
        org.mockito.kotlin.whenever(navia.isInitialized()).thenReturn(false)
        val database = org.mockito.kotlin.mock<com.nyx.nyxchat.data.local.database.AppDatabase>()

        DeviceWipeImpl.closing({ navia }, { database }, com.nyx.nyxchat.domain.auth.KeyGate())()

        org.mockito.kotlin.verify(navia, org.mockito.kotlin.never()).close()
    }

    @Test
    fun `finds every app_ directory of the data directory, and no other`() {
        val dataDir = tmp.newFolder("data")
        File(dataDir, "app_webview/Default/Cookies").apply { parentFile.mkdirs() }.writeText("x")
        File(dataDir, "app_textures/t.bin").apply { parentFile.mkdirs() }.writeText("x")
        File(dataDir, "app_stray").writeText("a file, not a directory")
        File(dataDir, "files/f.bin").apply { parentFile.mkdirs() }.writeText("x")
        File(dataDir, "cache_app_x").mkdirs()

        val found = DeviceWipeImpl.appDirectories(dataDir).map { it.name }.sorted()

        assertEquals(listOf("app_textures", "app_webview"), found)
    }

    @Test
    fun `empties the app_ directories, the WebView's among them`() = runTest {
        val dataDir = tmp.newFolder("data")
        val webview = File(dataDir, "app_webview").also { File(it, "Default/Cookies").apply { parentFile.mkdirs() }.writeText("x") }
        val other = File(dataDir, "app_other").also { File(it, "o.bin").apply { parentFile.mkdirs() }.writeText("x") }
        val wipe = DeviceWipeImpl(
            closeStores = {},
            directories = { DeviceWipeImpl.appDirectories(dataDir) },
            eraseKeystore = {},
            ioDispatcher = Dispatchers.Unconfined,
        )

        wipe.wipe()

        listOf(webview, other).forEach { d ->
            assertTrue("${d.name} stays as a directory", d.isDirectory)
            assertEquals("${d.name} is empty", 0, d.listFiles()!!.size)
        }
    }
}
