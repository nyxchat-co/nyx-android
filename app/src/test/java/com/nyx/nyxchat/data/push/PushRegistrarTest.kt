package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.util.Base64

/**
 * Pins the registrar of `docs/protocols/push.md`, "Registration" against a fake control client, one
 * [ControlResult] at a time:
 * - on by default from the PIN: the first connection whose session lists `push/1` registers, and a
 *   connection without it sends nothing and contacts no Firebase server;
 * - `push-register` carries `fcm`, the token, a fresh device push key and `wakes`, which is
 *   `["message"]` while message notifications can show, plus `ring` while the session lists `call/2`
 *   and the ring can show; each attempt gets a
 *   fresh id and a fresh key in the slot that is not current;
 * - an ACK makes the key current, deletes the previous one, and records the day and the `wakes`;
 * - `forbidden` and `invalid` replace the token and register the new one; `rate_limited` and
 *   `unavailable` with `retry_after_s` leave the registration for a later connection; `unavailable`
 *   without `retry_after_s` was overtaken by a later push frame of the account, so the frame is not
 *   sent again and its key does not become current; no answer, a lost connection and a frame that
 *   was never written leave it for a later connection too;
 * - the 7-day refresh, the change of `wakes`, and `push-unregister "fcm"` when they become empty;
 * - one push frame at a time, each built from the intent at send time, pending-register and
 *   pending-unregister never both set;
 * - the Settings switch and the logout, with their Firebase clean-up, and a token deletion the
 *   logout could not make, made first at the next sync.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PushRegistrarTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val keystore = JcaPushKeystore()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }
    private val store by lazy { PushStateStore(keystore) { noBackupDir } }
    private val keys = DevicePushKeys(keystore)
    private val tokenClient = RecordingTokenClient()
    private val tokens by lazy { PushTokens(tokenClient, store, dispatcher) { noBackupDir } }
    private val control = FakePushControl()
    private val notifier = FakeWakeNotifier()
    private val switchSignal = BackgroundDeliverySwitchSignal()
    private val gateway = FakeUnifiedPushGateway()
    private val endpointSignal = PushEndpointSignal()
    private var playServices = PlayServicesStatus.READY

    /** The app-long scope the switch's work runs on; on the test dispatcher, so advanceUntilIdle runs it. */
    private val appScope = CoroutineScope(dispatcher + SupervisorJob())
    private var today = DAY
    private var level = PrivacyLevel.STANDARD
    private var raisePending = false

    private fun TestScope.registrar() = newPushRegistrar(
        control = control,
        store = store,
        keys = keys,
        tokens = tokens,
        availability = BackgroundDeliveryAvailability(firebaseConfigured = true) { playServices },
        wakeNotifier = notifier,
        switchSignal = switchSignal,
        ioDispatcher = dispatcher,
        scope = appScope,
        today = { today },
        gateway = gateway,
        endpointSignal = endpointSignal,
        level = { level },
        raisePending = { raisePending },
    )

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    private suspend fun PushRegistrar.moveTo(target: PrivacyLevel) {
        level = target
        selectTransport()
    }

    /** A registration made earlier: the token, the key in [slot], the day and `["message"]`. */
    private fun registered(slot: DevicePushKeySlot = DevicePushKeySlot.A, day: Long = DAY) {
        keystore.importDeviceKey(slot.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        store.update {
            it.copy(
                token = "token-0",
                firebaseContacted = true,
                currentKey = slot,
                registeredDay = day,
                registeredWakes = setOf(PushWakeType.MESSAGE),
            )
        }
    }

    /** The install marker the install's first registration leaves, written as [PushTokens] writes it. */
    private fun markInstallTokenReplaced() {
        File(noBackupDir, "push").mkdirs()
        File(noBackupDir, "push/install_marker").createNewFile()
    }

    // the gate

    @Test
    fun `should send nothing and contact no Firebase server on a connection without push-1`() = test {
        // Given - an old mediator, or today's production
        control.listsPush = false

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should send nothing and contact no Firebase server when Google Play services is missing`() = test {
        // Given
        playServices = PlayServicesStatus.GONE

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should register nothing at the Maximum level, and a logout there leaves the push off for the next account`() = test {
        level = PrivacyLevel.MAXIMUM

        registrar().syncOnConnection()
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)

        registrar().removeRegistration()
        assertFalse(store.read().on)
    }

    @Test
    fun `should take a registration off at the Maximum level when the switch was not turned off`() = test {
        // Given - registered with the switch on, and the level moved to Maximum before it was written
        registered()
        level = PrivacyLevel.MAXIMUM

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(PUSH_UNREGISTER, control.sent.single().type)
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertNull(store.read().registeredDay)
        assertTrue(tokenClient.calls.contains("delete"))
    }

    @Test
    fun `should keep the Google registration and its token while Play services is only updating`() = test {
        // Given
        registered()
        playServices = PlayServicesStatus.BUSY

        // When
        registrar().syncOnConnection()

        // Then - nothing is torn down, and the next sync finds Google again
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertTrue(store.read().on)
        assertEquals(PushTransportKind.FCM, store.read().transport)
        assertEquals(DAY, store.read().registeredDay)
    }

    @Test
    fun `should take the old transport's row off at Maximum when a move was not finished`() = test {
        // Given - Google registered, then moved to a push app that has not registered yet, and no registration owed
        registered()
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH, registeredDay = null, currentKey = null, previousTransport = PushTransportKind.FCM, pendingRegister = false) }

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertNull(store.read().previousTransport)
    }

    @Test
    fun `should send no token when the level rises to Maximum while the token is being fetched`() = test {
        // Given
        markInstallTokenReplaced()
        tokenClient.onFetch = { level = PrivacyLevel.MAXIMUM }

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
    }

    // the first registration

    @Test
    fun `should register on the first push-1 connection after the PIN, replacing the install's token first`() = test {
        // When
        registrar().syncOnConnection()

        // Then - the install's token was replaced, then registered
        assertEquals(listOf("delete", "fetch"), tokenClient.calls)
        val frame = control.sent.single()
        assertEquals(PUSH_REGISTER, frame.type)
        assertEquals("fcm", frame.members.getString("platform"))
        assertEquals("token-1", frame.members.getString("token"))
        assertEquals("""["message"]""", frame.members.getJSONArray("wakes").toString())
        assertEquals(setOf("platform", "token", "push_key", "wakes"), frame.members.keys().asSequence().toSet())
    }

    @Test
    fun `should send the key it imported, as 32 bytes in base64url without padding`() = test {
        // When
        registrar().syncOnConnection()

        // Then
        val encoded = control.sent.single().members.getString("push_key")
        assertEquals(43, encoded.length)
        assertFalse(encoded.contains('='))
        val sentKey = Base64.getUrlDecoder().decode(encoded)
        assertTrue(sentKey.contentEquals(keystore.importedKeys.getValue(DevicePushKeySlot.A.alias)))
    }

    @Test
    fun `should make the key current and record the day and wakes on an ACK`() = test {
        // When
        registrar().syncOnConnection()

        // Then
        val state = store.read()
        assertEquals(DevicePushKeySlot.A, state.currentKey)
        assertEquals(DAY, state.registeredDay)
        assertEquals(setOf(PushWakeType.MESSAGE), state.registeredWakes)
        assertFalse(state.pendingRegister)
        assertEquals("token-1", state.token)
        assertTrue(state.firebaseContacted)
    }

    @Test
    fun `should not replace the token again once the install's token was replaced`() = test {
        // Given
        markInstallTokenReplaced()

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(listOf("fetch"), tokenClient.calls)
        assertEquals(1, control.sent.size)
    }

    @Test
    fun `should register nothing while message notifications cannot show`() = test {
        // Given
        notifier.canShow = false

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    // when it registers again

    @Test
    fun `should send nothing while the registration is current`() = test {
        // Given
        registered()
        today = DAY + 6

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should refresh after 7 days with a fresh key in the other slot`() = test {
        // Given
        registered(DevicePushKeySlot.A)
        val oldKey = keystore.importedKeys.getValue(DevicePushKeySlot.A.alias)
        today = DAY + 7

        // When
        registrar().syncOnConnection()

        // Then - B became current and A was deleted
        val sentKey = Base64.getUrlDecoder().decode(control.sent.single().members.getString("push_key"))
        assertFalse(sentKey.contentEquals(oldKey))
        assertTrue(sentKey.contentEquals(keystore.importedKeys.getValue(DevicePushKeySlot.B.alias)))
        assertEquals(DevicePushKeySlot.B, store.read().currentKey)
        assertEquals(DAY + 7, store.read().registeredDay)
        assertFalse(keystore.importedKeys.containsKey(DevicePushKeySlot.A.alias))
    }

    @Test
    fun `should refresh when the clock went back before the registration day`() = test {
        // Given
        registered(day = DAY)
        today = DAY - 1

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(PUSH_REGISTER, control.sent.single().type)
    }

    @Test
    fun `should register again when pending-register is set`() = test {
        // Given - a new token arrived, or a wake opened under neither alias
        registered()
        store.update { it.requestingRegister() }

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(PUSH_REGISTER, control.sent.single().type)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should unregister fcm when message notifications can no longer show, and register again when they can`() = test {
        // Given
        registered()
        notifier.canShow = false

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(listOf(PUSH_UNREGISTER), control.sent.map { it.type })
        assertEquals("fcm", control.sent.single().members.getString("platform"))
        val state = store.read()
        assertEquals(emptySet<PushWakeType>(), state.registeredWakes)
        assertNull(state.currentKey)
        assertNull(state.registeredDay)
        assertTrue(keystore.importedKeys.isEmpty())

        // When - the user allows them again
        notifier.canShow = true
        registrar().syncOnConnection()

        // Then
        assertEquals(listOf(PUSH_UNREGISTER, PUSH_REGISTER), control.sent.map { it.type })
        assertEquals(setOf(PushWakeType.MESSAGE), store.read().registeredWakes)
    }

    @Test
    fun `should register ring only while the session lists call-1 and the ring can show`() = test {
        // (listsCall, canShowRing) to the wakes registered
        val cases = listOf(
            Triple(true, true, """["message","ring"]"""),
            Triple(true, false, """["message"]"""),
            Triple(false, true, """["message"]"""),
        )
        cases.forEach { (listsCall, canShowRing, wakes) ->
            control.sent.clear()
            control.listsCall = listsCall
            notifier.canShowRing = canShowRing

            registrar().syncOnConnection()

            assertEquals("listsCall=$listsCall canShowRing=$canShowRing", wakes, control.sent.single().members.getJSONArray("wakes").toString())
            store.update { it.requestingRegister() }
        }
    }

    @Test
    fun `should register again, for the change of wakes alone, once a session lists call-1`() = test {
        // Given - registered on a mediator without calls
        val registrar = registrar()
        registrar.syncOnConnection()
        assertEquals(setOf(PushWakeType.MESSAGE), store.read().registeredWakes)

        // When - the next connection lists call/2
        control.listsCall = true
        registrar.syncOnConnection()

        // Then
        assertEquals("""["message","ring"]""", control.sent.last().members.getJSONArray("wakes").toString())
        assertEquals(setOf(PushWakeType.MESSAGE, PushWakeType.RING), store.read().registeredWakes)
    }

    @Test
    fun `should register again without ring once the session drops call-1 or the ring cannot show`() = test {
        // (listsCall, canShowRing) on the connection after one that registered both
        listOf(false to true, true to false).forEach { (listsCall, canShowRing) ->
            control.listsCall = true
            notifier.canShowRing = true
            val registrar = registrar()
            registrar.syncOnConnection()
            assertEquals(setOf(PushWakeType.MESSAGE, PushWakeType.RING), store.read().registeredWakes)

            control.listsCall = listsCall
            notifier.canShowRing = canShowRing
            registrar.syncOnConnection()

            val label = "listsCall=$listsCall canShowRing=$canShowRing"
            assertEquals(label, """["message"]""", control.sent.last().members.getJSONArray("wakes").toString())
            assertEquals(label, setOf(PushWakeType.MESSAGE), store.read().registeredWakes)
        }
    }

    @Test
    fun `should register ring alone while message notifications cannot show`() = test {
        // Given
        control.listsCall = true
        notifier.canShow = false

        // When
        registrar().syncOnConnection()

        // Then - a registration, not an unregister
        val frame = control.sent.single()
        assertEquals(PUSH_REGISTER, frame.type)
        assertEquals("""["ring"]""", frame.members.getJSONArray("wakes").toString())
        assertEquals(setOf(PushWakeType.RING), store.read().registeredWakes)
    }

    // each answer to push-register

    @Test
    fun `should mint a fresh id and a fresh key for every attempt`() = test {
        // Given - the first attempt goes unanswered
        control.answers += ControlResult.TimedOut
        val registrar = registrar()

        // When - this connection, then the next
        registrar.syncOnConnection()
        registrar.syncOnConnection()

        // Then
        assertEquals(2, control.sent.size)
        assertNotEquals(control.sent[0].id, control.sent[1].id)
        assertNotEquals(control.sent[0].members.getString("push_key"), control.sent[1].members.getString("push_key"))
    }

    @Test
    fun `should replace the token and register the new one when the token is registered elsewhere`() = test {
        // Given
        registered()
        store.update { it.requestingRegister() }
        control.answers += ControlResult.Nacked(NackCode.FORBIDDEN, null)

        // When
        registrar().syncOnConnection()

        // Then - deleteToken, a fresh token, and its registration on the same connection
        assertEquals(listOf("fetch", "delete", "fetch", "fetch"), tokenClient.calls)
        assertEquals(listOf("token-1", "token-2"), control.sent.map { it.members.getString("token") })
        assertEquals("token-2", store.read().token)
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should replace the token and register the new one when the mediator finds the body invalid`() = test {
        // Given
        registered()
        store.update { it.requestingRegister() }
        control.answers += ControlResult.Nacked(NackCode.INVALID, null)

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(listOf("token-1", "token-2"), control.sent.map { it.members.getString("token") })
        assertFalse(store.read().pendingRegister)
    }

    @Test
    fun `should replace the token once per connection`() = test {
        // Given
        registered()
        store.update { it.requestingRegister() }
        control.answers += ControlResult.Nacked(NackCode.FORBIDDEN, null)
        control.answers += ControlResult.Nacked(NackCode.FORBIDDEN, null)

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(2, control.sent.size)
        assertTrue(store.read().pendingRegister)
        assertEquals(DevicePushKeySlot.A, store.read().currentKey)
    }

    @Test
    fun `should leave a rate-limited registration for a later connection`() = test {
        assertLeftForLaterConnection(ControlResult.Nacked(NackCode.RATE_LIMITED, 600))
    }

    @Test
    fun `should leave a registration refused as unavailable with a retry time for a later connection`() = test {
        assertLeftForLaterConnection(ControlResult.Nacked(NackCode.UNAVAILABLE, 30))
    }

    @Test
    fun `should not resend an overtaken registration, nor make its key current`() = test {
        assertLeftForLaterConnection(ControlResult.Nacked(NackCode.UNAVAILABLE, null))
    }

    @Test
    fun `should leave a registration for a later connection on every other refusal`() = test {
        listOf(NackCode.STALE_SESSION, NackCode.REPLAYED, NackCode.TOO_LARGE, NackCode.GONE, NackCode.NOT_CALLABLE).forEach { code ->
            assertLeftForLaterConnection(ControlResult.Nacked(code, null), reset = true)
        }
    }

    @Test
    fun `should leave an unanswered registration for a later connection`() = test {
        assertLeftForLaterConnection(ControlResult.TimedOut)
    }

    @Test
    fun `should leave a registration whose connection was lost for a later connection`() = test {
        assertLeftForLaterConnection(ControlResult.ConnectionLost)
    }

    @Test
    fun `should leave a registration that was never written for a later connection`() = test {
        ControlResult.NotSent.Reason.entries.forEach { reason ->
            assertLeftForLaterConnection(ControlResult.NotSent(reason), reset = true)
        }
    }

    @Test
    fun `should leave a registration answered with a content reply for a later connection`() = test {
        assertLeftForLaterConnection(ControlResult.Replied("https://didcomm.org/navia/1.0/other", "{}"))
    }

    /**
     * A 7-day refresh of a registration current under A gets [answer]: on this connection nothing
     * more is sent, A stays current and keeps its key, and the attempt's key in B does not become
     * current; the next connection sends a new frame, with a fresh id and a fresh key.
     */
    private suspend fun TestScope.assertLeftForLaterConnection(answer: ControlResult, reset: Boolean = false) {
        if (reset) {
            control.sent.clear()
            control.answers.clear()
            keystore.importedKeys.clear()
        }
        registered(DevicePushKeySlot.A)
        today = DAY + 7
        control.answers += answer
        val registrar = registrar()

        registrar.syncOnConnection()

        assertEquals("$answer: frames on this connection", 1, control.sent.size)
        val state = store.read()
        assertEquals("$answer: the current key", DevicePushKeySlot.A, state.currentKey)
        assertTrue("$answer: the current key was deleted", keystore.importedKeys.containsKey(DevicePushKeySlot.A.alias))
        assertTrue("$answer: no registration left pending", state.pendingRegister)
        assertEquals("$answer: the day moved", DAY, state.registeredDay)

        registrar.syncOnConnection()

        assertEquals("$answer: no new frame on the next connection", 2, control.sent.size)
        assertNotEquals(control.sent[0].id, control.sent[1].id)
        assertNotEquals(control.sent[0].members.getString("push_key"), control.sent[1].members.getString("push_key"))
        assertEquals(DevicePushKeySlot.B, store.read().currentKey)
        assertFalse(store.read().pendingRegister)
        today = DAY
    }

    @Test
    fun `should keep a request that came in while the frame was out`() = test {
        // Given - FCM hands over a new token while the registration waits for its answer
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        val sync = launch { registrar.syncOnConnection() }
        runCurrent()
        assertEquals(1, control.sent.size)
        tokenClient.current = "token-new"
        PushWakeHandler(store, keys, notifier, PushEndpointSignal(), noRing()).onNewToken("token-new")

        // When - the first registration is ACKed
        control.pending = null
        answer.complete(ControlResult.Acked)
        sync.join()

        // Then - the new token is registered right after, on the same connection
        assertEquals(listOf("token-1", "token-new"), control.sent.map { it.members.getString("token") })
        assertFalse(store.read().pendingRegister)
    }

    // one frame at a time

    @Test
    fun `should send the next push frame only once the previous one is answered`() = test {
        // Given - a registration waiting for its answer
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        val sync = launch { registrar.syncOnConnection() }
        runCurrent()

        // When - the user turns background delivery off meanwhile
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        runCurrent()

        // Then - nothing more is written while the first frame waits
        assertEquals(listOf(PUSH_REGISTER), control.sent.map { it.type })

        // When - the registration is answered
        control.pending = null
        answer.complete(ControlResult.Acked)
        sync.join()
        advanceUntilIdle()

        // Then - the unregister follows it, and the ACKed key did not become current behind the switch
        assertEquals(listOf(PUSH_REGISTER, PUSH_UNREGISTER), control.sent.map { it.type })
        assertEquals("*", control.sent[1].members.getString("platform"))
        assertNull(store.read().currentKey)
    }

    @Test
    fun `should send only the latest intent when the switch moves twice before an answer`() = test {
        // Given - registered, and an unregister waiting for its answer
        registered()
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        runCurrent()
        assertEquals(listOf(PUSH_UNREGISTER), control.sent.map { it.type })

        // When - off and on again before the answer
        registrar.moveTo(PrivacyLevel.STANDARD)
        val state = store.read()

        // Then - the registration is owed, and the unregister stays owed until its answer: it may be refused
        assertTrue(state.pendingRegister)
        assertTrue(state.pendingUnregister)

        // When
        control.pending = null
        answer.complete(ControlResult.Acked)
        advanceUntilIdle()

        // Then - a registration built from the intent now: on, with a fresh token and key
        assertEquals(listOf(PUSH_UNREGISTER, PUSH_REGISTER), control.sent.map { it.type })
        assertTrue(store.read().on)
        assertFalse(store.read().pendingRegister)
        assertFalse(store.read().pendingUnregister)
    }

    // the Settings switch

    @Test
    fun `should signal each turn from off to on, and no other write`() = test {
        // Given - a collector of the switch's turn-on signal, and the switch at its default
        val signals = mutableListOf<Unit>()
        backgroundScope.launch { switchSignal.turnedOn.collect { signals += it } }
        runCurrent()
        val registrar = registrar()

        // When - on while already on, then off twice
        registrar.moveTo(PrivacyLevel.STANDARD)
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        runCurrent()

        // Then - nothing was signalled
        assertEquals(0, signals.size)

        // When - on again, twice
        registrar.moveTo(PrivacyLevel.STANDARD)
        runCurrent()
        registrar.moveTo(PrivacyLevel.STANDARD)
        runCurrent()

        // Then - the turn from off to on was signalled once, after the state was written
        assertEquals(1, signals.size)
        assertTrue(store.read().on)
    }

    @Test
    fun `should unregister everything, then delete the token and the installation and both keys, when turned off`() = test {
        // Given
        registered()
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, ByteArray(32))

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        val frame = control.sent.single()
        assertEquals(PUSH_UNREGISTER, frame.type)
        assertEquals("*", frame.members.getString("platform"))
        assertEquals(listOf("delete", "deleteInstallation"), tokenClient.calls)
        assertTrue(keystore.importedKeys.isEmpty())
        val state = store.read()
        assertFalse(state.on)
        assertFalse(state.pendingUnregister)
        assertFalse(state.pendingRegister)
        assertFalse(state.firebaseContacted)
        assertNull(state.token)
    }

    @Test
    fun `should send the unregister before any Firebase call when turned off`() = test {
        // Given
        registered()
        control.onSend = { tokenClient.calls += "unregister" }

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("unregister", "delete", "deleteInstallation"), tokenClient.calls)
    }

    @Test
    fun `should keep the unregister pending without a connection and still clean up Firebase`() = test {
        // Given
        registered()
        control.listsPush = false
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(listOf("delete", "deleteInstallation"), tokenClient.calls)
        assertTrue(store.read().pendingUnregister)

        // When - the next connection with push/1
        control.listsPush = true
        registrar.syncOnConnection()

        // Then
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertFalse(store.read().pendingUnregister)
    }

    @Test
    fun `should keep the unregister pending when it is refused or unanswered`() = test {
        level = PrivacyLevel.MAXIMUM
        listOf(
            ControlResult.Nacked(NackCode.RATE_LIMITED, 60),
            ControlResult.Nacked(NackCode.UNAVAILABLE, 10),
            ControlResult.Nacked(NackCode.UNAVAILABLE, null),
            ControlResult.TimedOut,
            ControlResult.ConnectionLost,
            ControlResult.NotSent(ControlResult.NotSent.Reason.SOCKET_REFUSED),
        ).forEach { answer ->
            // Given
            store.update { PushState(on = false, pendingUnregister = true) }
            control.sent.clear()
            control.answers += answer

            // When
            registrar().syncOnConnection()

            // Then - one frame, not sent again on this connection, and still pending
            assertEquals("$answer", 1, control.sent.size)
            assertTrue("$answer", store.read().pendingUnregister)
            assertFalse("$answer", store.read().pendingRegister)
        }
    }

    @Test
    fun `should contact no Firebase server and unregister nothing when Maximum comes before any registration`() = test {
        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertEquals(emptyList<Sent>(), control.sent)
    }

    @Test
    fun `should neither register nor fetch a token while off`() = test {
        // Given
        level = PrivacyLevel.MAXIMUM
        store.update { it.copy(on = false) }
        val registrar = registrar()

        // When - connections, a refresh day, a pending request that came in before
        registrar.syncOnConnection()
        today += 30
        registrar.syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should register again when turned on`() = test {
        // Given
        store.update { it.copy(on = false) }
        markInstallTokenReplaced()

        // When
        registrar().moveTo(PrivacyLevel.STANDARD)
        advanceUntilIdle()

        // Then
        assertEquals(PUSH_REGISTER, control.sent.single().type)
        assertTrue(store.read().on)
        assertEquals(DevicePushKeySlot.A, store.read().currentKey)
    }

    @Test
    fun `should persist the state before it returns`() = test {
        // Given - a registration the mediator holds
        registered()

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)

        // Then - before any frame went out
        assertFalse(store.read().on)
        assertTrue(store.read().pendingUnregister)
    }

    @Test
    fun `should clean up after an unreadable state at the next connection`() = test {
        // Given - the state could not be read, so it reads as off with an unregister to come
        level = PrivacyLevel.MAXIMUM
        File(noBackupDir, "push").mkdirs()
        File(noBackupDir, "push/state").writeBytes(ByteArray(40) { 1 })
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32))

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertEquals(listOf("delete", "deleteInstallation"), tokenClient.calls)
        assertTrue(keystore.importedKeys.isEmpty())
    }

    // logout

    @Test
    fun `should unregister everything at logout, then delete the token, the installation, both keys and the state`() = test {
        // Given
        registered()
        control.onSend = { tokenClient.calls += "unregister" }

        // When
        registrar().removeRegistration()

        // Then
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertEquals(listOf("unregister", "delete", "deleteInstallation"), tokenClient.calls)
        assertTrue(keystore.importedKeys.isEmpty())
        assertEquals(PushState(), store.read())
        assertFalse(File(noBackupDir, "push/state").exists())
    }

    @Test
    fun `should clean up at logout whether or not the unregister was answered`() = test {
        // Given
        registered()
        control.pending = CompletableDeferred()

        // When
        registrar().removeRegistration()

        // Then
        assertEquals(listOf("delete", "deleteInstallation"), tokenClient.calls)
        assertTrue(keystore.importedKeys.isEmpty())
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should clean up at logout without a connection`() = test {
        // Given
        registered()
        control.listsPush = false

        // When
        registrar().removeRegistration()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(listOf("delete", "deleteInstallation"), tokenClient.calls)
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should contact no Firebase server at logout when no token was ever fetched`() = test {
        registrar().removeRegistration()

        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should keep the token deletion owed when it fails at logout, and make it first at the next sync`() = test {
        // Given - registered, and Firebase out of reach at the logout
        registered()
        tokenClient.deleteFailure = IOException("SERVICE_NOT_AVAILABLE")
        val registrar = registrar()

        // When
        registrar.removeRegistration()

        // Then - the account's state is gone, both keys too, and the deletion is owed
        assertEquals(listOf("delete"), tokenClient.calls)
        assertEquals(PushState.LOGGED_OUT_CLEAN_UP_OWED, store.read())
        assertTrue(store.read().on)
        assertTrue(keystore.importedKeys.isEmpty())

        // When - the next account's first connection, background delivery on as by default
        tokenClient.deleteFailure = null
        registrar.syncOnConnection()

        // Then - the token and the installation go before anything is registered, and the
        // registration carries a token fetched after them
        assertEquals(listOf("delete", "delete", "deleteInstallation", "fetch"), tokenClient.calls)
        assertEquals(listOf(PUSH_UNREGISTER, PUSH_REGISTER), control.sent.map { it.type })
        assertEquals("token-1", control.sent[1].members.getString("token"))
        assertFalse(store.read().pendingLogoutCleanUp)
    }

    @Test
    fun `should register nothing while the token deletion the logout owes keeps failing`() = test {
        // Given - a logout that could not delete the token
        registered()
        tokenClient.deleteFailure = IOException("SERVICE_NOT_AVAILABLE")
        val registrar = registrar()
        registrar.removeRegistration()
        control.sent.clear()

        // When - the next account's connections, Firebase still out of reach
        registrar.syncOnConnection()
        registrar.syncOnConnection()

        // Then - no registration could carry the old token, and each connection tried the deletion
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(listOf("delete", "delete", "delete"), tokenClient.calls)
        assertTrue(store.read().pendingLogoutCleanUp)
    }

    @Test
    fun `should not let a sync that waited behind the logout register afterwards`() = test {
        // Given - a registration waiting for its answer, and a second sync queued behind it
        registered()
        store.update { it.requestingRegister() }
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        val first = launch { registrar.syncOnConnection() }
        runCurrent()
        val second = launch { registrar.syncOnConnection() }
        runCurrent()

        // When - the user logs out, and the registration is answered
        val logout = launch { registrar.removeRegistration() }
        runCurrent()
        control.pending = null
        answer.complete(ControlResult.Acked)
        first.join()
        second.join()
        logout.join()

        // Then - the register, the logout's unregister, and nothing after it
        assertEquals(listOf(PUSH_REGISTER, PUSH_UNREGISTER), control.sent.map { it.type })
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should stop a running sync at its next frame once a logout came`() = test {
        // Given - a registration waiting for its answer, and a new token that would owe another
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        val sync = launch { registrar.syncOnConnection() }
        runCurrent()
        tokenClient.current = "token-new"
        PushWakeHandler(store, keys, notifier, PushEndpointSignal(), noRing()).onNewToken("token-new")

        // When - the user logs out, and then the registration is answered
        val logout = launch { registrar.removeRegistration() }
        runCurrent()
        control.pending = null
        answer.complete(ControlResult.Acked)
        sync.join()
        logout.join()

        // Then - no second registration after the logout, only its unregister
        assertEquals(listOf(PUSH_REGISTER, PUSH_UNREGISTER), control.sent.map { it.type })
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should not let the next account's sync overlap a removal that is still deleting the token`() = test {
        // Given - a logout held at the deletion of the FCM token
        registered()
        val gate = CompletableDeferred<Unit>()
        tokenClient.deleteGate = gate
        val registrar = registrar()
        val logout = launch { registrar.removeRegistration() }
        runCurrent()

        // When - the next account connects meanwhile, and the deletion then ends
        val sync = launch { registrar.syncOnConnection() }
        runCurrent()
        tokenClient.deleteGate = null
        gate.complete(Unit)
        logout.join()
        sync.join()

        // Then - the unregister of the old account, then exactly one registration of the new one, which stays recorded
        assertEquals(listOf(PUSH_UNREGISTER, PUSH_REGISTER), control.sent.map { it.type })
        val state = store.read()
        assertNotNull(state.registeredDay)
        assertTrue(state.firebaseContacted)
    }

    @Test
    fun `should drop the held registration before the first network call of a logout`() = test {
        // Given - a logout held at the deletion of the FCM token
        registered()
        val gate = CompletableDeferred<Unit>()
        tokenClient.deleteGate = gate
        val logout = launch { registrar().removeRegistration() }

        // When - the app is killed there
        runCurrent()
        val state = store.read()
        gate.complete(Unit)
        logout.join()

        // Then - the state no longer reads as a current registration, and owes the deletion of the token
        assertNull(state.registeredDay)
        assertNull(state.currentKey)
        assertEquals(emptySet<PushWakeType>(), state.registeredWakes)
        assertTrue(state.pendingLogoutCleanUp)
        assertTrue(state.firebaseContacted)
    }

    @Test
    fun `should not mark the phone registered when the answer to a registration comes after the logout ended`() = test {
        // Given - a registration whose answer is slow, and a logout that gives up waiting behind it
        registered()
        store.update { it.requestingRegister() }
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer
        val registrar = registrar()
        val sync = launch { registrar.syncOnConnection() }
        runCurrent()
        val logout = launch { registrar.removeRegistration() }
        testScheduler.advanceTimeBy(PushRegistrar.LOGOUT_UNREGISTER_WAIT_MS + 1)
        logout.join()

        // When - the answer comes
        control.pending = null
        answer.complete(ControlResult.Acked)
        sync.join()

        // Then
        assertEquals(PushState(), store.read())
    }

    // logs

    @Test
    fun `should owe the unregister at Maximum while a registration or an unfinished move is held, and not before or after`() = test {
        val registrar = registrar()
        registered()
        assertFalse(registrar.isUnregisterOwed())

        registrar.moveTo(PrivacyLevel.MAXIMUM)
        assertTrue(registrar.isUnregisterOwed())

        registrar.syncOnConnection()
        assertFalse(registrar.isUnregisterOwed())
    }

    @Test
    fun `should log neither the token nor the device push key`() = test {
        // Given
        ShadowLog.clear()
        control.answers += ControlResult.Nacked(NackCode.FORBIDDEN, null)

        // When
        val registrar = registrar()
        registrar.syncOnConnection()
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()
        registrar.removeRegistration()

        // Then
        val secrets = control.sent.flatMap { listOf(it.members.optString("token"), it.members.optString("push_key")) }.filter { it.isNotEmpty() } +
            listOf("token-1", "token-2")
        val logged = ShadowLog.getLogs().joinToString("\n") { it.msg }
        secrets.forEach { secret -> assertFalse("logged a secret", logged.contains(secret)) }
    }

    // ring dismiss

    /** Registered with `message` and `ring` at the Standard level: the mediator was told the phone takes a dismiss. */
    private suspend fun TestScope.registeredWithDismiss(): PushRegistrar {
        control.listsCall = true
        val registrar = registrar()
        registrar.syncOnConnection()
        control.sent.clear()
        return registrar
    }

    @Test
    fun `should say it takes a dismiss only beside a ring at the Standard level`() = test {
        listOf(
            Triple(PrivacyLevel.STANDARD, true, true as Boolean?),
            Triple(PrivacyLevel.STANDARD, false, null),
            Triple(PrivacyLevel.TOR, true, null),
        ).forEach { (at, listsCall, dismiss) ->
            control.sent.clear()
            store.clear()
            level = at
            control.listsCall = listsCall

            registrar().syncOnConnection()

            assertEquals("$at, call listed: $listsCall", dismiss, control.sent.single().members.opt("dismiss"))
            assertEquals("$at, call listed: $listsCall", dismiss == true, store.read().dismissHeld)
        }
    }

    @Test
    fun `should register once more a registration that has a ring and has not said it takes a dismiss`() = test {
        registered()
        store.update { it.copy(registeredWakes = setOf(PushWakeType.MESSAGE, PushWakeType.RING)) }
        control.listsCall = true
        val registrar = registrar()

        registrar.syncOnConnection()
        registrar.syncOnConnection()

        assertEquals(true, control.sent.single().members.get("dismiss"))
    }

    @Test
    fun `should withdraw the dismiss before a raise, waiting for the ACK, and ask again only once the raise is over`() = test {
        // Given
        val registrar = registeredWithDismiss()
        val answer = CompletableDeferred<ControlResult>()
        control.pending = answer

        // When
        raisePending = true
        val withdrawal = async { registrar.withdrawRingDismiss() }
        runCurrent()

        // Then - the raise waits for the ACK
        assertFalse(withdrawal.isCompleted)
        assertEquals(false, control.sent.single().members.get("dismiss"))
        answer.complete(ControlResult.Acked)
        runCurrent()
        assertTrue(withdrawal.isCompleted)
        assertFalse(store.read().dismissHeld)

        // and while it is under way, a registration asks for none
        control.pending = null
        control.sent.clear()
        store.update { it.requestingRegister() }
        registrar.syncOnConnection()
        assertFalse(control.sent.single().members.has("dismiss"))

        // and it did not happen after all: the registration says it takes one again
        control.sent.clear()
        raisePending = false
        registrar.syncOnConnection()
        assertEquals(true, control.sent.single().members.get("dismiss"))
    }

    @Test
    fun `should take the registration off when the mediator refuses the frame or the token`() = test {
        for (code in listOf(NackCode.INVALID, NackCode.FORBIDDEN)) {
            store.clear()
            val registrar = registeredWithDismiss()
            control.answers += ControlResult.Nacked(code, null)

            raisePending = true
            registrar.withdrawRingDismiss()
            raisePending = false

            assertEquals("$code", listOf(PushRegistrar.TYPE_REGISTER, PushRegistrar.TYPE_UNREGISTER), control.sent.map { it.type })
            assertEquals("*", control.sent[1].members.getString("platform"))
            assertFalse("$code", store.read().dismissHeld)
            assertNull("$code", store.read().currentKey)
        }
    }

    @Test
    fun `should keep the registration and owe the withdrawal when it could not be made`() = test {
        val failures: List<Pair<String, () -> Unit>> = listOf(
            "rate limited" to { control.answers += ControlResult.Nacked(NackCode.RATE_LIMITED, 60) },
            "unavailable" to { control.answers += ControlResult.Nacked(NackCode.UNAVAILABLE, 5) },
            "stale session" to { control.answers += ControlResult.Nacked(NackCode.STALE_SESSION, null) },
            "not answered" to { control.answers += ControlResult.TimedOut },
            "connection lost" to { control.answers += ControlResult.ConnectionLost },
            "not sent" to { control.answers += ControlResult.NotSent(ControlResult.NotSent.Reason.NAVIA_CLOSED) },
            "any other exception" to { control.onSend = { throw IllegalStateException("broken") } },
        )
        for ((case, fail) in failures) {
            store.clear()
            control.onSend = {}
            val registrar = registeredWithDismiss()
            fail()

            raisePending = true
            registrar.withdrawRingDismiss()
            raisePending = false

            assertEquals(case, listOf(PushRegistrar.TYPE_REGISTER), control.sent.map { it.type })
            assertTrue(case, store.read().dismissHeld)
            assertEquals(case, DAY, store.read().registeredDay)
            assertNotNull(case, store.read().currentKey)
        }
    }

    @Test
    fun `should withdraw with the token on record and ask Google nothing`() = test {
        // Given - Google cannot be reached, and a fetch would delete the token first
        val registrar = registeredWithDismiss()
        val onRecord = store.read().token
        tokenClient.calls.clear()
        tokenClient.deleteFailure = IOException("blocked")
        tokenClient.onFetch = { throw IOException("blocked") }
        File(noBackupDir, "push/install_marker").delete()

        // When
        raisePending = true
        registrar.withdrawRingDismiss()

        // Then
        val frame = control.sent.single()
        assertEquals(PushRegistrar.TYPE_REGISTER, frame.type)
        assertEquals(onRecord, frame.members.getString("token"))
        assertEquals(false, frame.members.get("dismiss"))
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertFalse(store.read().dismissHeld)
    }

    @Test
    fun `should withdraw with the endpoint on record and ask the push app nothing`() = test {
        // Given
        control.listsCall = true
        control.listsUnifiedPush = true
        control.vapid = "vapid"
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        store.update {
            it.copy(
                transport = PushTransportKind.UNIFIED_PUSH,
                token = "https://push.example/endpoint",
                webPush = WebPushKeys("p256dh", "auth"),
                vapid = "vapid",
                currentKey = DevicePushKeySlot.A,
                registeredDay = DAY,
                registeredWakes = setOf(PushWakeType.MESSAGE, PushWakeType.RING),
                dismissHeld = true,
            )
        }
        gateway.failure = IllegalStateException("the push app is not asked")
        val registrar = registrar()
        advanceUntilIdle()
        control.sent.clear()
        gateway.calls.clear()

        // When
        raisePending = true
        registrar.withdrawRingDismiss()

        // Then
        val frame = control.sent.single()
        assertEquals("unifiedpush", frame.members.getString("platform"))
        assertEquals("https://push.example/endpoint", frame.members.getString("endpoint"))
        assertEquals(false, frame.members.get("dismiss"))
        assertEquals(emptyList<String>(), gateway.calls)
        assertFalse(store.read().dismissHeld)
    }

    @Test
    fun `should take the registration off at a raise when nothing could be registered`() = test {
        val registrar = registeredWithDismiss()
        notifier.canShow = false
        notifier.canShowRing = false

        registrar.withdrawRingDismiss()

        assertEquals(PushRegistrar.TYPE_UNREGISTER, control.sent.single().type)
        assertFalse(store.read().dismissHeld)
    }

    @Test
    fun `should not hold a raise back with no connection, and withdraw on the next one`() = test {
        // Given
        val registrar = registeredWithDismiss()
        control.listsPush = false
        val start = testScheduler.currentTime

        // When
        registrar.withdrawRingDismiss()

        // Then
        assertEquals(start, testScheduler.currentTime)
        assertEquals(emptyList<Sent>(), control.sent)
        assertTrue(store.read().dismissHeld)

        // and at the new level, the next connection withdraws it
        level = PrivacyLevel.TOR
        control.listsPush = true
        registrar.syncOnConnection()
        assertEquals(false, control.sent.single().members.get("dismiss"))
        assertFalse(store.read().dismissHeld)
    }

    @Test
    fun `should hold a raise back three seconds at most for a silent socket, and keep the withdrawal owed`() = test {
        val registrar = registeredWithDismiss()
        control.pending = CompletableDeferred()
        val start = testScheduler.currentTime

        registrar.withdrawRingDismiss()

        assertEquals(3_000L, testScheduler.currentTime - start)
        assertTrue(store.read().dismissHeld)
        assertNotNull(store.read().registeredDay)
    }

    @Test
    fun `should send nothing at a raise while the mediator was never told of a dismiss, and forget it at Maximum`() = test {
        registered()
        registrar().withdrawRingDismiss()
        assertEquals(emptyList<Sent>(), control.sent)

        store.update { it.copy(dismissHeld = true) }
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        assertEquals(PushRegistrar.TYPE_UNREGISTER, control.sent.single().type)
        assertFalse(store.read().dismissHeld)
    }

    private companion object {
        const val PUSH_REGISTER = "https://didcomm.org/navia/1.0/push-register"
        const val PUSH_UNREGISTER = "https://didcomm.org/navia/1.0/push-unregister"

        /** An epoch day: 2025-10-05. */
        const val DAY = 20_366L
    }
}
