package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import org.json.JSONObject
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

/**
 * Pins the push state of `docs/protocols/push.md`: it lives in `noBackupFilesDir/push/`, sealed
 * under the push state key (an Android Keystore key that needs no user authentication), starts at
 * the defaults (background delivery on, nothing pending), keeps what was written across processes,
 * takes over the "off" marker of the step-3 switch, and fails closed when it cannot be read.
 *
 * Robolectric for org.json only; the Keystore is [JcaPushKeystore].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PushStateStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keystore = JcaPushKeystore()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }

    private fun store(dir: File = noBackupDir) = PushStateStore(keystore) { dir }

    @Test
    fun `should start at the defaults`() {
        val state = store().read()

        assertEquals(PushState(), state)
        assertTrue(state.on)
        assertFalse(state.pendingRegister)
        assertFalse(state.pendingUnregister)
    }

    @Test
    fun `should write nothing while it is only read`() {
        store().read()

        assertFalse(noBackupDir.exists())
    }

    @Test
    fun `should keep every field across processes`() {
        // Given
        val written = PushState(
            on = true,
            token = "fcm-token",
            firebaseContacted = true,
            pendingRegister = true,
            registerRequests = 3,
            pendingUnregister = false,
            registeredDay = 20_366,
            registeredWakes = setOf(PushWakeType.MESSAGE),
            currentKey = DevicePushKeySlot.B,
            pendingLogoutCleanUp = true,
            transport = PushTransportKind.UNIFIED_PUSH,
            webPush = WebPushKeys("B" + "p".repeat(86), "a".repeat(22)),
            vapid = "B" + "v".repeat(86),
            distributorLost = true,
            endpointRefused = true,
            previousTransport = PushTransportKind.FCM,
            declinedDistributors = setOf("org.ntfy", "io.example.up"),
            approvedDistributor = "io.example.up",
            approvedDistributorCert = "ab12",
            quietUntilMs = 1_700_000_000_000,
            soleChat = "chat-1",
        )

        // When
        store().update { written }

        // Then - a store of a later process reads it all back
        assertEquals(written, store().read())
    }

    @Test
    fun `should keep the state sealed in one file under the no-backup directory`() {
        // When
        store().update { it.copy(token = "fcm-token-in-clear") }

        // Then
        val files = noBackupDir.walkTopDown().filter { it.isFile }.toList()
        assertEquals(listOf(File(noBackupDir, "push/state")), files)
        val bytes = files.single().readBytes()
        assertFalse("the token is on disk in clear", String(bytes, Charsets.ISO_8859_1).contains("fcm-token-in-clear"))
        assertFalse("the state is on disk in clear", String(bytes, Charsets.ISO_8859_1).contains("pending"))
    }

    @Test
    fun `a state that says the registration takes a ring dismiss asks for it once more, and keeps an unregister owed`() {
        // Given - the file of a build that asked for one
        store().update { PushState(token = "fcm-token", registeredDay = 20_366, registerRequests = 1, pendingUnregister = true) }
        val file = File(noBackupDir, "push/state")
        val aad = "nyx-push-state/1".toByteArray()
        val json = JSONObject(String(keystore.openState(file.readBytes(), aad))).put("dismiss_held", true)
        file.writeBytes(keystore.sealState(json.toString().toByteArray(), aad))

        // When
        val read = store().read()

        // Then
        assertEquals(true to 2, read.pendingRegister to read.registerRequests)
        assertTrue(read.pendingUnregister)
        // A state written since says nothing of it any more
        store().update { it.copy(pendingRegister = false) }
        assertFalse(store().read().pendingRegister)
    }

    @Test
    fun `should hand back the state an update wrote`() {
        val state = store().update { it.copy(pendingRegister = true) }

        assertTrue(state.pendingRegister)
    }

    @Test
    fun `should read a restored install at the defaults`() {
        // Given - the state of the handset the data came from
        store(File(folder.root, "first")).update { it.copy(on = false, token = "old") }

        // Then - the no-backup directory did not travel
        assertEquals(PushState(), store(File(folder.root, "restored")).read())
    }

    @Test
    fun `should fail closed when the state key is lost`() {
        // Given
        store().update { it.copy(token = "fcm-token", registeredDay = 1) }
        keystore.stateKeyLost = true

        // Then - off, with an unregister and the Firebase clean-up to come
        assertEquals(PushState.UNREADABLE, store().read())
    }

    @Test
    fun `should fail closed on a damaged file`() {
        // Given
        File(noBackupDir, "push").mkdirs()
        File(noBackupDir, "push/state").writeBytes(ByteArray(40) { 7 })

        // Then
        val state = store().read()
        assertEquals(PushState.UNREADABLE, state)
        assertFalse(state.on)
        assertTrue(state.pendingUnregister)
        assertTrue(state.firebaseContacted)
    }

    @Test
    fun `should replace an unreadable state with the next write`() {
        // Given
        File(noBackupDir, "push").mkdirs()
        File(noBackupDir, "push/state").writeBytes(ByteArray(40) { 7 })

        // When - the user turns background delivery on again
        store().update { it.requestingRegister().copy(on = true) }

        // Then
        val state = store().read()
        assertTrue(state.on)
        assertTrue(state.pendingRegister)
        assertFalse(state.pendingUnregister)
    }

    @Test
    fun `should forget everything when cleared`() {
        // Given
        store().update { it.copy(token = "fcm-token", pendingRegister = true) }

        // When
        store().clear()

        // Then - the file is gone and a later process starts at the defaults
        assertEquals(PushState(), store().read())
        assertEquals(emptyList<File>(), noBackupDir.walkTopDown().filter { it.isFile }.toList())
    }

    @Test
    fun `should serve reads from memory once loaded`() {
        // Given
        val store = store()
        store.update { it.copy(pendingRegister = true) }
        keystore.stateKeyLost = true

        // Then - the same store does not open the file again
        assertTrue(store.read().pendingRegister)
    }

    @Test
    fun `should count a new register request and clear a pending unregister`() {
        val state = PushState(pendingUnregister = true, registerRequests = 4).requestingRegister()

        assertTrue(state.pendingRegister)
        assertFalse(state.pendingUnregister)
        assertEquals(5, state.registerRequests)
    }

    @Test
    fun `should keep the token out of its string form`() {
        val text = PushState(token = "fcm-token-secret").toString()

        assertFalse(text, text.contains("fcm-token-secret"))
    }

    @Test
    fun `should keep the endpoint, its keys and the VAPID key out of the string form`() {
        val text = PushState(
            transport = PushTransportKind.UNIFIED_PUSH,
            token = "https://push.example/up/secret-endpoint",
            webPush = WebPushKeys("B" + "p".repeat(86), "a".repeat(22)),
            vapid = "B" + "v".repeat(86),
        ).toString()

        listOf("secret-endpoint", "p".repeat(86), "a".repeat(22), "v".repeat(86)).forEach { secret ->
            assertFalse(text, text.contains(secret))
        }
    }

    @Test
    fun `should default to Google with no endpoint, no keys and no loss`() {
        val state = PushState()

        assertEquals(PushTransportKind.FCM, state.transport)
        assertEquals(null, state.webPush)
        assertEquals(null, state.vapid)
        assertFalse(state.distributorLost)
        assertFalse(state.endpointRefused)
        assertEquals(null, state.previousTransport)
    }
}
