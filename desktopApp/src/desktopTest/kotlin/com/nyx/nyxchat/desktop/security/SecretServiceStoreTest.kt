package com.nyx.nyxchat.desktop.security

import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

/** Runs the store against a shell script that behaves like `secret-tool` over a plain file. */
class SecretServiceStoreTest {
    private lateinit var scratch: File
    private lateinit var tool: File
    private lateinit var argLog: File

    @BeforeTest
    fun setUp() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        scratch = Files.createTempDirectory("nyx-secret").toFile()
        argLog = File(scratch, "args.log")
        tool = File(scratch, "secret-tool").apply {
            writeText(
                """
                #!/bin/sh
                echo "${'$'}*" >> '${argLog.path}'
                case "${'$'}1" in
                  store) cat > '${scratch.path}/value' ;;
                  lookup) [ -f '${scratch.path}/value' ] && cat '${scratch.path}/value' ;;
                  clear) rm -f '${scratch.path}/value' ;;
                esac
                exit 0
                """.trimIndent(),
            )
            setExecutable(true)
        }
    }

    @AfterTest
    fun tearDown() {
        if (::scratch.isInitialized) scratch.deleteRecursively()
    }

    private fun store(tool: String = this.tool.path) = SecretServiceStore("chat.nyx.test", "key", tool)

    @Test
    fun `the secret goes in and comes back, and the tool is given it on stdin only`() {
        val secret = ByteArray(32) { it.toByte() }

        store().write(secret)

        assertContentEquals(secret, store().read())
        assertEquals(Base64.getEncoder().encodeToString(secret), File(scratch, "value").readText())
        assertFalse(argLog.readText().contains(Base64.getEncoder().encodeToString(secret)))
    }

    @Test
    fun `a missing secret reads as null, and delete removes one`() {
        assertNull(store().read())

        store().write(ByteArray(32) { 7 })
        store().delete()

        assertNull(store().read())
    }

    @Test
    fun `the store is available when the tool answers quietly`() {
        assertTrue(store().available)
    }

    @Test
    fun `the store is unavailable with no tool`() {
        assertFalse(store(tool = File(scratch, "absent").path).available)
    }

    @Test
    fun `the store is unavailable when the tool reports an error`() {
        File(scratch, "failing").apply {
            writeText("#!/bin/sh\necho 'Cannot autolaunch D-Bus' >&2\nexit 1\n")
            setExecutable(true)
        }

        assertFalse(store(tool = File(scratch, "failing").path).available)
    }
}
