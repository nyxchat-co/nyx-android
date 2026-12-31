package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.call.RingWakeHandler
import com.nyx.nyxchat.domain.call.DismissToken
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.Base64

/**
 * Pins what a wake does (`docs/protocols/push.md`, "The push"): it posts the notification
 * of each kind it carries, or the neutral "New message" when it cannot be read, and nothing else.
 * The one state it may write is pending-register, when its payload opens under neither device push
 * key alias, or the Keystore cannot read either. A message that is not a version 1 wake, every wake
 * while background delivery is off, and every wake while a logout's token deletion is owed, posts
 * nothing and writes nothing. Nothing here dials or touches the socket, the database or Navia: the
 * handler is built from the push state, the device push keys and the notifier alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PushWakeHandlerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keystore = JcaPushKeystore()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }
    private val store by lazy { PushStateStore(keystore) { noBackupDir } }
    private val notifier = RecordingWakeNotifier()
    private val endpointSignal = PushEndpointSignal()

    /** What opening the device push key at an alias throws, as an Android Keystore that cannot read the entry does. */
    private val unreadable = mutableMapOf<String, Exception>()

    private val deviceKeystore = object : PushKeystore by keystore {
        override fun openWithDeviceKey(alias: String, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? {
            unreadable[alias]?.let { throw it }
            return keystore.openWithDeviceKey(alias, nonce, ciphertext, aad)
        }
    }
    private val ring: RingWakeHandler = mock()
    private val handler by lazy { PushWakeHandler(store, DevicePushKeys(deviceKeystore), notifier, endpointSignal, ring) }

    private fun registeredUnder(slot: DevicePushKeySlot, key: ByteArray = KEY) {
        keystore.importDeviceKey(slot.alias, key)
        store.update { it.copy(currentKey = slot, registeredDay = 20_000, registeredWakes = setOf(PushWakeType.MESSAGE)) }
    }

    private fun stateFileBytes(): ByteArray? = File(noBackupDir, "push/state").takeIf { it.isFile }?.readBytes()

    // readable wakes

    @Test
    fun `should post the chat kind for a chat wake`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should post each kind's notification for a coalesced wake`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x09))

        assertEquals(listOf(setOf(NotificationKind.CHAT, NotificationKind.CONNECTION)), notifier.posted)
    }

    @Test
    fun `should post again for a duplicate wake`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(listOf(setOf(NotificationKind.CHAT), setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should open a wake sealed under the pending key`() {
        // Given - A is current; the attempt in flight imported its key into B
        registeredUnder(DevicePushKeySlot.A)
        val pending = ByteArray(32) { 0x42 }
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, pending)

        // When
        handler.onMessage(wake(pending, kinds = 0x08))

        // Then
        assertEquals(listOf(setOf(NotificationKind.CONNECTION)), notifier.posted)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should write nothing for a wake it reads`() {
        // Given
        registeredUnder(DevicePushKeySlot.A)
        val before = stateFileBytes()!!

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then
        assertTrue(before.contentEquals(stateFileBytes()!!))
    }

    // unreadable wakes

    @Test
    fun `should hand a ring wake to the ring hook and post nothing for it`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x04, ringId = 7L))

        verify(ring).onRing(any(), any(), eq(7L), anyOrNull())
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertFalse("a wake that opened sets nothing", store.read().pendingRegister)
    }

    @Test
    fun `should hand the ring hook the dismiss token of the wake, and none for a secret of zeros`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x04, ringId = 7L, secret = ByteArray(8) { 9 }))
        handler.onMessage(wake(KEY, kinds = 0x04, ringId = 8L))

        val tokens = argumentCaptor<DismissToken>()
        verify(ring).onRing(any(), any(), eq(7L), tokens.capture())
        assertArrayEquals(ByteBuffer.allocate(8).putLong(7L).array() + ByteArray(8) { 9 }, tokens.firstValue.bytes)
        verify(ring).onRing(any(), any(), eq(8L), isNull())
    }

    @Test
    fun `should post a message silently beside a generic ring, and aloud once it is over`() {
        registeredUnder(DevicePushKeySlot.A)
        whenever(ring.isRinging).thenReturn(true, false)

        handler.onMessage(wake(KEY, kinds = 0x01))
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.quiet)

        handler.onMessage(wake(KEY, kinds = 0x01))
        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should hand a cancel wake to the ring hook and post nothing when it names no kind`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x10, ringId = 7L))

        verify(ring).onCancel(7L)
        verify(ring, never()).onRing(any(), any(), any(), anyOrNull())
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should post the kinds a cancel wake carries beside the cancel`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x11, ringId = 7L))

        verify(ring).onCancel(7L)
        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should post New message for zero kinds, an unknown bit and an unknown format`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(wake(KEY, kinds = 0x00))
        handler.onMessage(wake(KEY, kinds = 0x20))
        handler.onMessage(wake(KEY, kinds = 0x01, format = 0x02))

        assertEquals(List(3) { setOf(NotificationKind.MESSAGE) }, notifier.posted)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should post New message and set pending-register for a wake that opens under neither alias`() {
        // Given
        registeredUnder(DevicePushKeySlot.A)
        val requestsBefore = store.read().registerRequests

        // When - sealed under a key the app no longer holds
        handler.onMessage(wake(ByteArray(32) { 0x77 }, kinds = 0x01))

        // Then
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        val state = store.read()
        assertTrue(state.pendingRegister)
        assertEquals(requestsBefore + 1, state.registerRequests)
        assertEquals("only pending-register changed", DevicePushKeySlot.A, state.currentKey)
    }

    @Test
    fun `should treat a damaged payload as one that opens under neither alias`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onMessage(mapOf("v" to "1", "p" to "not a payload"))

        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        assertTrue(store.read().pendingRegister)
    }

    @Test
    fun `should set pending-register when it holds no device push key but a token`() {
        // Given - a token was recorded, no registration was ACKed yet
        store.update { it.copy(token = "a-token", firebaseContacted = true) }

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        assertTrue(store.read().pendingRegister)
    }

    @Test
    fun `should still post New message when pending-register cannot be written`() {
        // Given - a token is held, then the no-backup directory can no longer hold the push directory
        store.update { it.copy(token = "a-token", firebaseContacted = true) }
        noBackupDir.deleteRecursively()
        noBackupDir.writeText("not a directory")

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
    }

    @Test
    fun `should still try the other alias when the Keystore cannot read the current one`() {
        // Given - A is current but its entry cannot be read; the wake is sealed under the key in B
        registeredUnder(DevicePushKeySlot.A)
        val pending = ByteArray(32) { 0x42 }
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, pending)
        unreadable[DevicePushKeySlot.A.alias] = UnrecoverableKeyException("entry unreadable")

        // When
        handler.onMessage(wake(pending, kinds = 0x01))

        // Then
        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should post New message and set pending-register when the Keystore cannot read either alias`() {
        // Given
        registeredUnder(DevicePushKeySlot.A)
        unreadable[DevicePushKeySlot.A.alias] = UnrecoverableKeyException("entry unreadable")
        unreadable[DevicePushKeySlot.B.alias] = ProviderException("keystore daemon failed")

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then - as for a wake that opens under neither: the next connection registers a fresh key
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        assertTrue(store.read().pendingRegister)
    }

    // not a wake, and off

    @Test
    fun `should ignore a message that is not a version 1 wake`() {
        registeredUnder(DevicePushKeySlot.A)
        val before = stateFileBytes()!!

        handler.onMessage(mapOf("v" to "2", "p" to "x"))
        handler.onMessage(mapOf("other" to "data"))

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertTrue(before.contentEquals(stateFileBytes()!!))
    }

    @Test
    fun `should post nothing and write nothing while background delivery is off`() {
        // Given
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(on = false, pendingUnregister = true) }
        val before = stateFileBytes()!!

        // When - a readable wake, an unreadable one and dropped wakes
        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onMessage(wake(ByteArray(32) { 0x77 }, kinds = 0x01))
        handler.onDeletedMessages()

        // Then
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertTrue(before.contentEquals(stateFileBytes()!!))
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should post nothing and write nothing while the logout's token deletion is owed`() {
        // Given - a logout that could delete neither the token nor, here, the key in A
        registeredUnder(DevicePushKeySlot.A)
        store.update { PushState.LOGGED_OUT_CLEAN_UP_OWED }
        val before = stateFileBytes()!!

        // When - a wake that opens, one that does not, and dropped wakes, all for the account that
        // logged out
        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onMessage(wake(ByteArray(32) { 0x77 }, kinds = 0x01))
        handler.onDeletedMessages()

        // Then
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertTrue(before.contentEquals(stateFileBytes()!!))
    }

    @Test
    fun `should post nothing and write nothing at an install that holds no token, registration or key`() {
        // Given - the state of a fresh install, and of one whose data a duress PIN erased
        assertFalse(File(noBackupDir, "push/state").exists())

        // When - a readable wake, an unreadable one, a damaged one and dropped wakes
        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onMessage(mapOf("v" to "1", "p" to "not a payload"))
        handler.onDeletedMessages()

        // Then
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertFalse("a wake writes no push state there", File(noBackupDir, "push/state").exists())
    }

    @Test
    fun `should post nothing after the push state was cleared`() {
        // Given - a registered install whose push state and keys are then erased
        registeredUnder(DevicePushKeySlot.A)
        store.clear()
        File(noBackupDir, "push").deleteRecursively()
        keystore.deleteDeviceKey(DevicePushKeySlot.A.alias)

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onDeletedMessages()

        // Then
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertFalse(File(noBackupDir, "push/state").exists())
    }

    @Test
    fun `should post New message when FCM dropped wakes`() {
        store.update { it.copy(token = "a-token", firebaseContacted = true) }

        handler.onDeletedMessages()

        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        assertFalse(store.read().pendingRegister)
    }

    // muted chats and the one chat

    @Test
    fun `should post nothing for a chat wake while every chat that can wake the phone is muted`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(quietUntilMs = System.currentTimeMillis() + HOUR_MS) }

        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.quiet)
    }

    @Test
    fun `should post the neutral New message silently, not drop it, while the chats are muted`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(token = "a-token", quietUntilMs = System.currentTimeMillis() + HOUR_MS) }

        handler.onMessage(wake(KEY, kinds = 0x00))
        handler.onDeletedMessages()

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertEquals(listOf(setOf(NotificationKind.MESSAGE), setOf(NotificationKind.MESSAGE)), notifier.quiet)
    }

    @Test
    fun `should post a chat wake again once the mute has run out`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(quietUntilMs = System.currentTimeMillis() - 1) }

        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should still post a connection while the chats are muted, and leave the chat out of a coalesced wake`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(quietUntilMs = System.currentTimeMillis() + HOUR_MS) }

        handler.onMessage(wake(KEY, kinds = 0x09))

        assertEquals(listOf(setOf(NotificationKind.CONNECTION)), notifier.posted)
    }

    @Test
    fun `should name the one chat the phone has to the notifier`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(soleChat = "chat-1") }

        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(listOf("chat-1"), notifier.chats)
    }

    // the token

    @Test
    fun `should record a new token and set pending-register`() {
        handler.onNewToken("fresh-token")

        val state = store.read()
        assertEquals("fresh-token", state.token)
        assertTrue(state.firebaseContacted)
        assertTrue(state.pendingRegister)
        assertEquals(1, state.registerRequests)
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should leave the state alone for the token it already holds`() {
        store.update { it.copy(token = "same-token", firebaseContacted = true) }

        handler.onNewToken("same-token")

        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should record no token while background delivery is off`() {
        store.update { it.copy(on = false, pendingUnregister = true) }

        handler.onNewToken("fresh-token")

        val state = store.read()
        assertEquals(null, state.token)
        assertFalse(state.pendingRegister)
        assertTrue(state.pendingUnregister)
    }

    // UnifiedPush

    @Test
    fun `should post the wake a decrypted UnifiedPush message carries while UnifiedPush is selected`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT) }

        handler.onUnifiedPushMessage(upBody(wake(KEY, kinds = 0x01)), decrypted = true)

        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should post nothing for a UnifiedPush message the connector could not decrypt`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT) }
        val before = stateFileBytes()!!

        handler.onUnifiedPushMessage(upBody(wake(KEY, kinds = 0x01)), decrypted = false)

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertTrue(before.contentEquals(stateFileBytes()!!))
    }

    @Test
    fun `should post nothing and write nothing for a UnifiedPush body that is not a wake`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT) }
        val before = stateFileBytes()!!

        listOf("not json", "[]", """{"v":"2","p":"x"}""", "").forEach { body ->
            handler.onUnifiedPushMessage(body.toByteArray(), decrypted = true)
        }
        handler.onUnifiedPushMessage(ByteArray(257) { '{'.code.toByte() }, decrypted = true)

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
        assertTrue(before.contentEquals(stateFileBytes()!!))
    }

    @Test
    fun `should post nothing for a UnifiedPush message while Google is selected, and for an FCM message while UnifiedPush is`() {
        registeredUnder(DevicePushKeySlot.A)

        handler.onUnifiedPushMessage(upBody(wake(KEY, kinds = 0x01)), decrypted = true)
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)

        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT) }
        handler.onMessage(wake(KEY, kinds = 0x01))
        handler.onDeletedMessages()
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should keep posting wakes of the transport it replaced until the selected one is registered`() {
        // Given - Google was registered; UnifiedPush is selected and no endpoint has been ACKed
        registeredUnder(DevicePushKeySlot.A)
        store.update {
            it.copy(transport = PushTransportKind.UNIFIED_PUSH, previousTransport = PushTransportKind.FCM, registeredDay = null, registeredWakes = emptySet())
        }

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then
        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should keep posting the distributor's wakes while a move back to Google is not registered`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update {
            it.copy(transport = PushTransportKind.FCM, previousTransport = PushTransportKind.UNIFIED_PUSH, registeredDay = null, registeredWakes = emptySet())
        }

        handler.onUnifiedPushMessage(upBody(wake(KEY, kinds = 0x01)), decrypted = true)

        assertEquals(listOf(setOf(NotificationKind.CHAT)), notifier.posted)
    }

    @Test
    fun `should post nothing through the replaced transport once the selected one is registered`() {
        // Given - the ACK came; the old token is still to be deleted
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, previousTransport = PushTransportKind.FCM) }

        // When
        handler.onMessage(wake(KEY, kinds = 0x01))

        // Then
        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should post nothing through a transport that was never the previous one`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, registeredDay = null, registeredWakes = emptySet()) }

        handler.onMessage(wake(KEY, kinds = 0x01))

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should post nothing for a UnifiedPush message while background delivery is off`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(on = false, transport = PushTransportKind.UNIFIED_PUSH, pendingUnregister = true) }

        handler.onUnifiedPushMessage(upBody(wake(KEY, kinds = 0x01)), decrypted = true)

        assertEquals(emptyList<Set<NotificationKind>>(), notifier.posted)
    }

    @Test
    fun `should post New message and set pending-register for a UnifiedPush wake that opens under neither alias`() {
        registeredUnder(DevicePushKeySlot.A)
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT) }

        handler.onUnifiedPushMessage(upBody(wake(ByteArray(32) { 0x77 }, kinds = 0x01)), decrypted = true)

        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notifier.posted)
        assertTrue(store.read().pendingRegister)
    }

    @Test
    fun `should record a new endpoint with its keys and set pending-register while UnifiedPush is selected`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }

        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)

        val state = store.read()
        assertEquals(ENDPOINT, state.token)
        assertEquals(WebPushKeys(P256DH, AUTH), state.webPush)
        assertTrue(state.pendingRegister)
        assertFalse(state.distributorLost)
        assertFalse("UnifiedPush contacts no Firebase server", state.firebaseContacted)
    }

    @Test
    fun `should leave the state alone for the endpoint it already holds`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT, webPush = WebPushKeys(P256DH, AUTH)) }

        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)

        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should register again for the same endpoint with other keys`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT, webPush = WebPushKeys(P256DH, AUTH)) }

        handler.onNewEndpoint(ENDPOINT, "B" + "q".repeat(86), AUTH)

        assertTrue(store.read().pendingRegister)
        assertEquals("B" + "q".repeat(86), store.read().webPush?.p256dh)
    }

    @Test
    fun `should record no endpoint while Google is selected or background delivery is off`() {
        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)
        assertEquals(null, store.read().token)

        store.update { it.copy(on = false, transport = PushTransportKind.UNIFIED_PUSH, pendingUnregister = true) }
        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)

        val state = store.read()
        assertEquals(null, state.token)
        assertFalse(state.pendingRegister)
    }

    @Test
    fun `should record no token while UnifiedPush is selected`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }

        handler.onNewToken("fresh-token")

        assertEquals(null, store.read().token)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should count an endpoint without usable keys as a failed registration and record nothing`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }

        listOf(
            Triple(ENDPOINT, null, AUTH),
            Triple(ENDPOINT, P256DH, null),
            Triple(ENDPOINT, "short", AUTH),
            Triple(ENDPOINT, P256DH, "short"),
            Triple(ENDPOINT, "B" + "=".repeat(86), AUTH),
            Triple("", P256DH, AUTH),
            Triple("https://push.example/" + "x".repeat(2048), P256DH, AUTH),
            Triple("http://push.example/up/1", P256DH, AUTH),
            Triple("https://user:secret@push.example/up/1", P256DH, AUTH),
            Triple("https://push.example:8443/up/1", P256DH, AUTH),
            Triple("https:///up/1", P256DH, AUTH),
            Triple("https://push.example/up 1", P256DH, AUTH),
        ).forEach { (url, p256dh, auth) -> handler.onNewEndpoint(url, p256dh, auth) }

        assertEquals(null, store.read().token)
        assertEquals(null, store.read().webPush)
        assertFalse(store.read().pendingRegister)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `should signal each answer of the distributor, a recorded endpoint, a refusal and a failure alike`() = runTest {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        var signals = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { endpointSignal.changes.collect { signals++ } }

        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)
        handler.onNewEndpoint(ENDPOINT, null, null)
        handler.onUnifiedPushRegistrationFailed()
        handler.onDistributorLost()

        assertEquals(4, signals)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `should tell the registrar only of an answer that changed the state`() = runTest {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        var recorded = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { endpointSignal.recorded.collect { recorded++ } }

        // A failed registration, and endpoints without usable keys, record nothing and start no sync
        handler.onUnifiedPushRegistrationFailed()
        handler.onNewEndpoint(ENDPOINT, null, null)
        handler.onNewEndpoint(ENDPOINT, "short", AUTH)
        assertEquals(0, recorded)

        // A recorded endpoint does, once; the same endpoint again changes nothing
        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)
        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)
        assertEquals(1, recorded)

        // A lost distributor does
        handler.onDistributorLost()
        assertEquals(2, recorded)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `should tell the registrar of no answer while UnifiedPush is not selected`() = runTest {
        var recorded = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { endpointSignal.recorded.collect { recorded++ } }

        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)
        handler.onDistributorLost()

        assertEquals(0, recorded)
    }

    @Test
    fun `should record a lost distributor, drop its endpoint, and never select Google`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, token = ENDPOINT, webPush = WebPushKeys(P256DH, AUTH), vapid = "v", pendingRegister = true) }

        handler.onDistributorLost()

        val state = store.read()
        assertTrue(state.distributorLost)
        assertEquals(null, state.token)
        assertEquals(null, state.webPush)
        assertEquals(null, state.vapid)
        assertFalse(state.pendingRegister)
        assertTrue(state.on)
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.transport)
    }

    @Test
    fun `should ignore a lost distributor the app itself unregistered`() {
        // Given - Google is selected, as after a switch away from UnifiedPush
        store.update { it.copy(token = "fcm-token") }

        // When - the connector reports the unregistering the switch caused
        handler.onDistributorLost()

        // Then
        assertFalse(store.read().distributorLost)
        assertEquals("fcm-token", store.read().token)
    }

    @Test
    fun `should ignore a lost distributor while background delivery is off`() {
        store.update { it.copy(on = false, transport = PushTransportKind.UNIFIED_PUSH, pendingUnregister = true) }

        handler.onDistributorLost()

        assertFalse(store.read().distributorLost)
    }

    @Test
    fun `should record an endpoint again after a lost distributor and clear the loss`() {
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, distributorLost = true) }

        handler.onNewEndpoint(ENDPOINT, P256DH, AUTH)

        assertFalse(store.read().distributorLost)
        assertEquals(ENDPOINT, store.read().token)
    }

    /** The JSON body a decrypted UnifiedPush message carries: the wake's members. */
    private fun upBody(wake: Map<String, String>): ByteArray = JSONObject(wake).toString().toByteArray()

    /** A version 1 wake sealed under [key] as the mediator seals it, with [kinds] and [format]. */
    private fun wake(key: ByteArray, kinds: Int, format: Int = 0x01, ringId: Long = 0L, secret: ByteArray = ByteArray(8)): Map<String, String> {
        val plaintext = byteArrayOf(format.toByte(), kinds.toByte()) + ByteBuffer.allocate(8).putLong(ringId).array() + secret
        val sealed = JcaPushKeystore.sealWith(key, ByteArray(12) { (it * 7).toByte() }, plaintext)
        return mapOf("v" to "1", "p" to Base64.getUrlEncoder().withoutPadding().encodeToString(sealed))
    }

    /** Records each post. */
    private class RecordingWakeNotifier : WakeNotifier {
        val posted = mutableListOf<Set<NotificationKind>>()
        val chats = mutableListOf<String>()
        val quiet = mutableListOf<Set<NotificationKind>>()

        override fun notifyWake(kinds: Set<NotificationKind>) {
            posted += kinds
        }

        override fun notifyChatWake(chat: String) {
            chats += chat
        }

        override fun notifyQuietWake(kinds: Set<NotificationKind>) {
            quiet += kinds
        }

        override fun canShowMessageWakes(): Boolean = true

        override fun canShowRing(): Boolean = true
    }

    private companion object {
        val KEY = ByteArray(32) { (it + 1).toByte() }
        const val HOUR_MS = 3_600_000L
        const val ENDPOINT = "https://push.example/up/abc"
        val P256DH = "B" + "p".repeat(86)
        val AUTH = "a".repeat(22)
    }
}
