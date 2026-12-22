package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Pins the install's token reset (`docs/protocols/push.md`, "What a woken app does") where it runs, in the token of the
 * install's first registration ([PushTokens.tokenForRegistration]): the token is deleted before the
 * fresh one is fetched, the install marker lives under the no-backup directory and survives a new
 * process, a restored install (no marker there) replaces its token again, and a failed replacement
 * leaves the install unmarked, so the next registration tries again. Nothing runs it before a
 * registration needs a token. Robolectric for the push state's org.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PushTokensTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val keystore = JcaPushKeystore()
    private val client = RecordingTokenClient()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }

    /** The token calls and the push state of one process on [dir]. */
    private fun tokens(dir: File = noBackupDir) = PushTokens(client, PushStateStore(keystore) { dir }, dispatcher) { dir }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    @Test
    fun `should replace the install's token at its first registration, deleting before it fetches`() = test {
        // When
        val token = tokens().tokenForRegistration()

        // Then - and the token is recorded with a registration owed
        assertEquals(listOf("delete", "fetch"), client.calls)
        assertEquals("fresh-token", token)
        val state = PushStateStore(keystore) { noBackupDir }.read()
        assertEquals("fresh-token", state.token)
        assertTrue(state.firebaseContacted)
        assertTrue(state.pendingRegister)
    }

    @Test
    fun `should keep the install marker under the no-backup directory, so a later process only fetches`() = test {
        // Given
        tokens().tokenForRegistration()
        client.calls.clear()

        // When - a registration of a later process
        tokens().tokenForRegistration()

        // Then
        assertEquals(listOf("fetch"), client.calls)
        assertTrue(File(noBackupDir, "push/install_marker").isFile)
    }

    @Test
    fun `should replace the token again on a restored install, whose no-backup directory has no marker`() = test {
        // Given - the marker of one install
        tokens(File(folder.root, "first")).tokenForRegistration()
        client.calls.clear()

        // When - a restore lands on a device whose no-backup directory has none
        tokens(File(folder.root, "restored")).tokenForRegistration()

        // Then
        assertEquals(listOf("delete", "fetch"), client.calls)
    }

    @Test
    fun `should leave the install unmarked when the replacement fails, so the next registration tries again`() = test {
        // Given
        client.deleteFailure = IOException("SERVICE_NOT_AVAILABLE")
        val tokens = tokens()

        // When
        val thrown = runCatching { tokens.tokenForRegistration() }.exceptionOrNull()

        // Then - nothing was fetched and the install is unmarked
        assertTrue("expected the failure, got $thrown", thrown is IOException)
        assertEquals(listOf("delete"), client.calls)
        assertFalse(File(noBackupDir, "push/install_marker").exists())

        // When - the next registration, Firebase back
        client.deleteFailure = null
        tokens.tokenForRegistration()

        // Then
        assertEquals(listOf("delete", "delete", "fetch"), client.calls)
        assertTrue(File(noBackupDir, "push/install_marker").isFile)
    }

    @Test
    fun `should touch no file and no Firebase server until a registration asks`() = test {
        // When
        tokens()

        // Then
        assertEquals(emptyList<String>(), client.calls)
        assertFalse(noBackupDir.exists())
    }

    /** Records each call in order; a failure set beforehand is thrown by that call. */
    private class RecordingTokenClient : PushTokenClient {
        val calls = mutableListOf<String>()
        var deleteFailure: Exception? = null

        override suspend fun deleteToken() {
            calls += "delete"
            deleteFailure?.let { throw it }
        }

        override suspend fun fetchToken(): String {
            calls += "fetch"
            return "fresh-token"
        }

        override suspend fun deleteInstallation() {
            calls += "deleteInstallation"
        }
    }
}
