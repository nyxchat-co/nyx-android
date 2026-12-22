package com.nyx.nyxchat.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith

class BundledNativesTest {
    private val directory = Files.createTempDirectory("natives").toFile()

    private fun properties(sqlite: Boolean = true, jna: Boolean = true, nosys: String? = "true"): (String) -> String? {
        if (sqlite) File(directory, "libsqlitejdbc.so").writeText("x")
        if (jna) File(directory, "libjnidispatch.so").writeText("x")
        return mapOf(
            "org.sqlite.lib.path" to directory.path,
            "org.sqlite.lib.name" to "libsqlitejdbc.so",
            "jna.boot.library.path" to directory.path,
            "jna.nosys" to nosys,
        )::get
    }

    @Test
    fun `bundled libraries pass`() = verifyBundledNatives(properties())

    @Test
    fun `a missing sqlite library fails`() {
        assertFailsWith<IllegalStateException> { verifyBundledNatives(properties(sqlite = false)) }
    }

    @Test
    fun `a missing JNA library fails`() {
        assertFailsWith<IllegalStateException> { verifyBundledNatives(properties(jna = false)) }
    }

    @Test
    fun `JNA allowed to search the system fails`() {
        assertFailsWith<IllegalStateException> { verifyBundledNatives(properties(nosys = null)) }
    }

    @Test
    fun `unset properties fail`() {
        assertFailsWith<IllegalArgumentException> { verifyBundledNatives { null } }
    }
}

class NaviaNativesTest {
    private val directory = Files.createTempDirectory("navia").toFile()
    private val library = File(directory, "libnavia_core.so").apply { writeText("core") }
    private val wrongHash = "d3b3a3aa0fb5b2a7d6fef8cd12ae2a1e5e0d26c0bbd8c36ac84c6e1b3dd55d6a"

    private fun pin(hash: String) = "# comment\n$hash  libnavia_core.so\n"

    @Test
    fun `a file with its pinned hash passes`() {
        verifyNaviaNatives(directory, pin(contentSha256(library)))
    }

    @Test
    fun `a changed file fails`() {
        assertFailsWith<IllegalStateException> { verifyNaviaNatives(directory, pin(wrongHash)) }
    }

    @Test
    fun `a missing file fails`() {
        library.delete()
        assertFailsWith<IllegalStateException> { verifyNaviaNatives(directory, pin(wrongHash)) }
    }

    @Test
    fun `the system name follows the os and the architecture`() {
        kotlin.test.assertEquals("macos-arm64", systemName("Mac OS X", "aarch64"))
        kotlin.test.assertEquals("windows-x64", systemName("Windows 11", "amd64"))
        kotlin.test.assertEquals("linux-arm64", systemName("Linux", "arm64"))
    }
}
