package com.nyx.nyxchat.desktop.security

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

class DesktopAppDirsTest {
    private lateinit var scratch: File

    @BeforeTest
    fun setUp() {
        scratch = Files.createTempDirectory("nyx-dirs").toFile()
    }

    @AfterTest
    fun tearDown() {
        scratch.deleteRecursively()
    }

    @Test
    fun `each OS keeps the data in its own local place`() {
        assertEquals(File("/Users/example/Library/Application Support/Nyx"), DesktopAppDirs.resolve("Mac OS X", "/Users/example", { null }).root)
        assertEquals(File("C:\\Users\\ana\\AppData\\Local", "Nyx"), DesktopAppDirs.resolve("Windows 11", "C:\\Users\\ana", mapOf("LOCALAPPDATA" to "C:\\Users\\ana\\AppData\\Local")::get).root)
        assertEquals(File("/home/ana/.local/share/nyx"), DesktopAppDirs.resolve("Linux", "/home/ana", { null }).root)
    }

    @Test
    fun `Linux honours XDG_DATA_HOME only when it is absolute`() {
        assertEquals(File("/data/xdg/nyx"), DesktopAppDirs.resolve("Linux", "/home/ana", mapOf("XDG_DATA_HOME" to "/data/xdg")::get).root)
        assertEquals(File("/home/ana/.local/share/nyx"), DesktopAppDirs.resolve("Linux", "/home/ana", mapOf("XDG_DATA_HOME" to "relative")::get).root)
    }

    @Test
    fun `Windows never uses the roaming profile`() {
        val root = DesktopAppDirs.resolve("Windows 10", "C:\\Users\\ana", { null }).root

        assertEquals(File("C:\\Users\\ana", "AppData/Local/Nyx"), root)
    }

    @Test
    fun `the directory is made closed to other users`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        val dirs = DesktopAppDirs(File(scratch, "a/b/nyx"))

        dirs.create()

        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(dirs.root.toPath()))
    }

    @Test
    fun `a second process cannot take the data directory while the first holds it`() {
        val dirs = DesktopAppDirs(File(scratch, "nyx")).apply { create() }

        val first = assertNotNull(InstanceLock.acquire(dirs))
        assertNull(InstanceLock.acquire(dirs))
        first.close()

        assertNotNull(InstanceLock.acquire(dirs)).close()
    }

    @Test
    fun `the folders of the seam sit under the root and exist when asked for`() {
        val dirs = DesktopAppDirs(File(scratch, "nyx")).apply { create() }

        assertEquals(dirs.root, dirs.files)
        assertEquals(File(dirs.root, "no-backup"), dirs.noBackupFiles)
        assertEquals(File(dirs.root, "cache"), dirs.cache)
        assertEquals(File(dirs.root, "room.db"), dirs.database("room.db"))
        assertTrue(dirs.noBackupFiles.isDirectory)
        assertTrue(dirs.cache.isDirectory)
    }
}
