package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * Pins the UnifiedPush half of the registrar (`docs/protocols/push.md`, "Registration")
 * against a fake control client and a fake connector:
 * - a UnifiedPush registration carries `unifiedpush`, the endpoint with its `p256dh` and `auth`, the
 *   device push key and `wakes`, and no `token`; it needs `unifiedpush/1` and a VAPID key, and
 *   asks the distributor, and contacts Firebase, only when both are there;
 * - switching registers the selected transport first and deletes what the other holds only after
 *   the ACK, and never deletes the device push keys while on; until then the old transport stays
 *   the previous one and keeps working;
 * - a distributor that answers with a failure is asked once per connection, not in a loop;
 * - the transport follows the privacy level and what the phone has, and a removed distributor
 *   falls back to Google by itself;
 * - a distributor is used only once the person approved it, with the signing certificate it had then;
 * - an endpoint the mediator refuses is replaced once, and said so when it stays refused;
 * - off and logout take the distributor's registration away with the rest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PushRegistrarUnifiedPushTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val keystore = JcaPushKeystore()
    private val noBackupDir by lazy { File(folder.root, "no_backup") }
    private val store by lazy { PushStateStore(keystore) { noBackupDir } }
    private val keys = DevicePushKeys(keystore)
    private val tokenClient = RecordingTokenClient()
    private val tokens by lazy { PushTokens(tokenClient, store, dispatcher) { noBackupDir } }
    private val control = FakePushControl().apply {
        listsUnifiedPush = true
        vapid = VAPID
    }
    private val notifier = FakeWakeNotifier()
    private val gateway = FakeUnifiedPushGateway().apply {
        installed = listOf(NTFY)
        saved = NTFY
    }
    private val endpointSignal = PushEndpointSignal()
    private val appScope = CoroutineScope(dispatcher + SupervisorJob())
    private var endpointCounter = 0
    private var playServices = PlayServicesStatus.GONE

    /** The person agreed to use [packageName], with the certificate it carries now. */
    private fun approve(packageName: String = NTFY) {
        store.update { it.copy(approvedDistributor = packageName, approvedDistributorCert = gateway.certificate(packageName)) }
    }

    @Before
    fun approveNtfy() = approve()

    private val wakeHandler by lazy { PushWakeHandler(store, keys, notifier, endpointSignal, noRing()) }

    private fun TestScope.registrar(
        firebaseConfigured: Boolean = true,
        routes: MediatorRouteStore? = null,
    ) = newPushRegistrar(
        control = control,
        store = store,
        keys = keys,
        tokens = tokens,
        availability = BackgroundDeliveryAvailability(firebaseConfigured) { playServices },
        wakeNotifier = notifier,
        switchSignal = BackgroundDeliverySwitchSignal(),
        ioDispatcher = dispatcher,
        scope = appScope,
        today = { DAY },
        gateway = gateway,
        endpointSignal = endpointSignal,
        level = { routes?.level?.value ?: level },
        wayBackStored = { routes?.returnLevel() != null },
    )

    private var level = PrivacyLevel.STANDARD

    @Test
    fun `should keep the approved distributor through the switch of the offer of Standard and back, and move for a Standard from Settings`() = test {
        playServices = PlayServicesStatus.READY
        distributorAnswers()
        registeredViaUnifiedPush()
        val routes = routeStore(torForAll = true)
        val registrar = registrar(routes = routes)
        suspend fun move(to: PrivacyLevel) {
            routes.setLevel(to)
            registrar.selectTransport()
            advanceUntilIdle()
        }

        routes.keepingWayBack(PrivacyLevel.TOR) { move(PrivacyLevel.STANDARD) }
        // A later connection of the same Standard, as after a restart
        registrar.syncOnConnection()
        advanceUntilIdle()

        assertEquals(PushTransportKind.UNIFIED_PUSH, store.read().transport)
        assertEquals("nothing was asked of Google", emptyList<String>(), tokenClient.calls)

        move(PrivacyLevel.TOR)
        assertEquals(PushTransportKind.UNIFIED_PUSH, store.read().transport)
        assertEquals(emptyList<String>(), tokenClient.calls)

        // Chosen in Settings, Standard is on Google as before
        move(PrivacyLevel.STANDARD)
        assertEquals(PushTransportKind.FCM, store.read().transport)
    }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    private suspend fun PushRegistrar.moveTo(target: PrivacyLevel) {
        level = target
        selectTransport()
    }

    /** A distributor that answers a registration at once with a fresh endpoint, as the connector's service records it. */
    private fun distributorAnswers() {
        gateway.onRegister = { _ ->
            endpointCounter++
            wakeHandler.onNewEndpoint("https://push.example/up/$endpointCounter", P256DH, AUTH)
        }
    }

    /** A UnifiedPush registration made earlier: the endpoint, the key in slot A, the day and `["message"]`. */
    private fun registeredViaUnifiedPush() {
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        store.update {
            it.copy(
                transport = PushTransportKind.UNIFIED_PUSH,
                token = "https://push.example/up/0",
                webPush = WebPushKeys(P256DH, AUTH),
                vapid = VAPID,
                currentKey = DevicePushKeySlot.A,
                registeredDay = DAY,
                registeredWakes = setOf(PushWakeType.MESSAGE),
            )
        }
    }

    private fun markInstallTokenReplaced() {
        File(noBackupDir, "push").mkdirs()
        File(noBackupDir, "push/install_marker").createNewFile()
    }

    // the gate

    @Test
    fun `should send nothing and ask the distributor for nothing on a connection without unifiedpush-1`() = test {
        // Given
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        control.listsUnifiedPush = false
        control.vapid = null

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(gateway.calls.contains("register"))
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should send nothing while the session carries no VAPID key`() = test {
        // Given
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        control.vapid = null

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(gateway.calls.contains("register"))
    }

    @Test
    fun `should register without Google Play services and never contact Firebase`() = test {
        // Given - a phone without Play services, the case UnifiedPush is for
        playServices = PlayServicesStatus.GONE
        distributorAnswers()

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals(PUSH_REGISTER, control.sent.single().type)
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertFalse(store.read().firebaseContacted)
    }

    @Test
    fun `should contact no Firebase server across every sync while UnifiedPush is selected`() = test {
        // Given
        playServices = PlayServicesStatus.READY
        distributorAnswers()
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // When - connections, a refresh day and a changed VAPID key
        registrar.syncOnConnection()
        control.vapid = OTHER_VAPID
        registrar.syncOnConnection()

        // Then
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should send nothing on a connection without push-1`() = test {
        // Given
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        control.listsPush = false

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(gateway.calls.contains("register"))
    }

    // the registration

    @Test
    fun `should register the endpoint with its WebPush keys and no token, and never touch Firebase`() = test {
        // Given
        distributorAnswers()
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        val frame = control.sent.single { it.type == PUSH_REGISTER }
        assertEquals("unifiedpush", frame.members.getString("platform"))
        assertEquals("https://push.example/up/1", frame.members.getString("endpoint"))
        assertEquals(P256DH, frame.members.getString("p256dh"))
        assertEquals(AUTH, frame.members.getString("auth"))
        assertEquals("""["message"]""", frame.members.getJSONArray("wakes").toString())
        assertEquals(setOf("platform", "endpoint", "p256dh", "auth", "push_key", "wakes"), frame.members.keys().asSequence().toSet())
        assertTrue("the frame needs unifiedpush/1", frame.unifiedPush)
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertEquals(listOf("register"), gateway.calls)
    }

    @Test
    fun `should make the key current and record the day, the wakes and the VAPID key on an ACK`() = test {
        // Given
        distributorAnswers()

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        val state = store.read()
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.transport)
        assertEquals(DevicePushKeySlot.A, state.currentKey)
        assertEquals(DAY, state.registeredDay)
        assertEquals(setOf(PushWakeType.MESSAGE), state.registeredWakes)
        assertEquals(VAPID, state.vapid)
        assertFalse(state.pendingRegister)
    }

    @Test
    fun `should leave a registration owed when the distributor gives no endpoint in time`() = test {
        // Given - a distributor that never answers
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertTrue(store.read().pendingRegister)
        assertNull(store.read().registeredDay)
    }

    @Test
    fun `should register the endpoint the distributor hands out after the sync gave up waiting`() = test {
        // Given - the first sync gave up
        val registrar = registrar()
        runCurrent()
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        assertEquals(emptyList<Sent>(), control.sent)

        // When - the distributor answers late
        wakeHandler.onNewEndpoint("https://push.example/late", P256DH, AUTH)
        advanceUntilIdle()

        // Then
        assertEquals("https://push.example/late", control.sent.single().members.getString("endpoint"))
    }

    @Test
    fun `should send nothing again while the registration is current`() = test {
        // Given
        registeredViaUnifiedPush()

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(gateway.calls.contains("register"))
    }

    @Test
    fun `should register again when the mediator's VAPID key changed`() = test {
        // Given
        registeredViaUnifiedPush()
        distributorAnswers()
        control.vapid = OTHER_VAPID

        // When
        registrar().syncOnConnection()

        // Then - the endpoint was made for the old key, so the distributor is asked for a new one
        assertEquals(listOf("register"), gateway.calls)
        assertEquals(1, control.sent.size)
        assertEquals(OTHER_VAPID, store.read().vapid)
    }

    @Test
    fun `should unregister unifiedpush when message notifications can no longer show`() = test {
        // Given
        registeredViaUnifiedPush()
        notifier.canShow = false

        // When
        registrar().syncOnConnection()

        // Then
        val frame = control.sent.single()
        assertEquals(PUSH_UNREGISTER, frame.type)
        assertEquals("unifiedpush", frame.members.getString("platform"))
    }

    // refusals

    @Test
    fun `should replace a refused endpoint once and register the new one`() = test {
        // Given
        distributorAnswers()
        control.answers += ControlResult.Nacked(NackCode.FORBIDDEN, null)

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - the distributor was unregistered, chosen again and asked for a fresh endpoint
        assertEquals(listOf("https://push.example/up/1", "https://push.example/up/2"), control.sent.map { it.members.getString("endpoint") })
        assertEquals(listOf("register", "unregister", "select:$NTFY", "register"), gateway.calls)
    }

    @Test
    fun `should say the endpoint was refused when the mediator finds it invalid, replace it once, and clear it on an ACK`() = test {
        // Given - the push server is one the mediator cannot reach: three registrations are all invalid
        distributorAnswers()
        repeat(3) { control.answers += ControlResult.Nacked(NackCode.INVALID, null) }
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - one replacement in the sync, one more try when the new endpoint arrived, and then it rests
        assertTrue(store.read().endpointRefused)
        assertEquals(3, control.sent.size)
        assertEquals(1, gateway.calls.count { it == "unregister" })

        // When - a later connection registers an endpoint the mediator takes
        registrar.syncOnConnection()

        // Then
        assertFalse(store.read().endpointRefused)
        assertEquals(DAY, store.read().registeredDay)
    }

    @Test
    fun `should not ask the distributor again and again for an endpoint that stays invalid`() = test {
        // Given
        distributorAnswers()
        repeat(100) { control.answers += ControlResult.Nacked(NackCode.INVALID, null) }
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        val asked = gateway.calls.count { it == "register" }

        // When - connections that find it still invalid
        registrar.syncOnConnection()
        registrar.syncOnConnection()
        advanceUntilIdle()

        // Then - each costs one frame and no new endpoint
        assertEquals(asked, gateway.calls.count { it == "register" })
        assertTrue(control.sent.size <= 5)
    }

    // switching

    @Test
    fun `should register unifiedpush first and delete the Google token only after the ACK`() = test {
        // Given - Google registered, Firebase holds a token
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        tokenClient.current = "token-0"
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }
        distributorAnswers()
        control.onSend = { frame -> tokenClient.calls += "sent:${frame.type.substringAfterLast('/')}" }

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - the frame went out before any Firebase deletion
        assertEquals(listOf("sent:push-register", "delete", "deleteInstallation"), tokenClient.calls)
        assertNull(tokenClient.current)
        val state = store.read()
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.transport)
        assertFalse(state.firebaseContacted)
        assertEquals(DevicePushKeySlot.B, state.currentKey)
        assertTrue("the device push key of the new registration stays", keystore.importedKeys.containsKey(DevicePushKeySlot.B.alias))
    }

    @Test
    fun `should keep the Google token while the unifiedpush registration is not answered`() = test {
        // Given
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        tokenClient.current = "token-0"
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }
        distributorAnswers()
        repeat(10) { control.answers += ControlResult.TimedOut }

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - the old registration is the only one that works, so its token stays
        assertEquals(emptyList<String>(), tokenClient.calls)
        assertEquals("token-0", tokenClient.current)
        assertNull(store.read().registeredDay)
    }

    @Test
    fun `should register Google first and unregister the distributor only after the ACK`() = test {
        // Given - UnifiedPush registered
        registeredViaUnifiedPush()
        markInstallTokenReplaced()
        playServices = PlayServicesStatus.READY
        control.onSend = { frame -> gateway.calls += "sent:${frame.type.substringAfterLast('/')}" }

        // When
        registrar().moveTo(PrivacyLevel.STANDARD)
        advanceUntilIdle()

        // Then
        assertEquals(listOf("sent:push-register", "unregister"), gateway.calls)
        val frame = control.sent.single()
        assertEquals("fcm", frame.members.getString("platform"))
        assertFalse("a Google registration needs only push/1", frame.unifiedPush)
        assertEquals(PushTransportKind.FCM, store.read().transport)
    }

    // the distributor

    @Test
    fun `should choose the transport from the level and from what the phone has`() = test {
        data class Case(val level: PrivacyLevel, val google: Boolean, val pushApp: Boolean, val expected: PushTransportKind?)
        listOf(
            Case(PrivacyLevel.STANDARD, google = true, pushApp = true, expected = PushTransportKind.FCM),
            Case(PrivacyLevel.STANDARD, google = true, pushApp = false, expected = PushTransportKind.FCM),
            Case(PrivacyLevel.STANDARD, google = false, pushApp = true, expected = PushTransportKind.UNIFIED_PUSH),
            Case(PrivacyLevel.STANDARD, google = false, pushApp = false, expected = null),
            Case(PrivacyLevel.TOR, google = true, pushApp = true, expected = PushTransportKind.UNIFIED_PUSH),
            Case(PrivacyLevel.TOR, google = true, pushApp = false, expected = PushTransportKind.FCM),
            Case(PrivacyLevel.TOR, google = false, pushApp = true, expected = PushTransportKind.UNIFIED_PUSH),
            Case(PrivacyLevel.TOR, google = false, pushApp = false, expected = null),
            Case(PrivacyLevel.MAXIMUM, google = true, pushApp = true, expected = null),
            Case(PrivacyLevel.MAXIMUM, google = false, pushApp = false, expected = null),
        ).forEach { case ->
            store.clear()
            gateway.saved = null
            gateway.installed = if (case.pushApp) listOf(NTFY) else emptyList()
            if (case.pushApp) approve()
            playServices = if (case.google) PlayServicesStatus.READY else PlayServicesStatus.GONE

            registrar().moveTo(case.level)

            val state = store.read()
            assertEquals("$case", case.expected != null, state.on)
            case.expected?.let { assertEquals("$case", it, state.transport) }
        }
    }

    @Test
    fun `should use only the approved distributor among several`() = test {
        // Given
        gateway.installed = listOf(NTFY, "io.example.up")
        gateway.saved = null
        approve("io.example.up")
        distributorAnswers()

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals("io.example.up", gateway.saved)
        assertEquals(PushTransportKind.UNIFIED_PUSH, store.read().transport)
    }

    @Test
    fun `should select no transport and ask once while an installed distributor has no answer at Medium`() = test {
        // Given - Google works, a push app is installed, and nothing was approved
        store.clear()
        playServices = PlayServicesStatus.READY
        gateway.saved = null
        distributorAnswers()
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - no transport, no registration, no call to the connector, and the question is up
        assertFalse(store.read().on)
        assertTrue(gateway.calls.none { it == "register" || it.startsWith("select") })
        assertEquals(emptyList<Sent>(), control.sent)
        assertEquals(DistributorConsentRequest(NTFY, "App $NTFY", GooglePush.AVAILABLE), registrar.request.value)
    }

    @Test
    fun `should say with the question what Google's push can do on this phone`() = test {
        store.clear()
        gateway.saved = null
        distributorAnswers()
        listOf(
            Triple(true, PlayServicesStatus.READY, GooglePush.AVAILABLE),
            Triple(true, PlayServicesStatus.GONE, GooglePush.NO_PLAY_SERVICES),
            Triple(false, PlayServicesStatus.READY, GooglePush.ABSENT),
        ).forEach { (firebase, services, googlePush) ->
            playServices = services
            val registrar = registrar(firebase)

            registrar.moveTo(PrivacyLevel.TOR)
            advanceUntilIdle()

            assertEquals("$firebase $services", googlePush, registrar.request.value?.googlePush)
        }
    }

    @Test
    fun `should select the distributor once it is approved`() = test {
        // Given
        store.clear()
        gateway.saved = null
        distributorAnswers()
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)

        // When
        registrar.approve(NTFY)
        advanceUntilIdle()

        // Then
        val state = store.read()
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.transport)
        assertEquals(NTFY, state.approvedDistributor)
        assertEquals(gateway.certificate(NTFY), state.approvedDistributorCert)
        assertEquals(NTFY, gateway.saved)
        assertNull(registrar.request.value)
    }

    @Test
    fun `should fall back to Google when the distributor is declined, and to none without Google`() = test {
        data class Case(val google: Boolean, val expected: PushTransportKind?)
        listOf(Case(google = true, expected = PushTransportKind.FCM), Case(google = false, expected = null)).forEach { case ->
            store.clear()
            gateway.saved = null
            playServices = if (case.google) PlayServicesStatus.READY else PlayServicesStatus.GONE
            val registrar = registrar()
            registrar.moveTo(PrivacyLevel.TOR)

            registrar.decline(NTFY)
            advanceUntilIdle()

            val state = store.read()
            assertEquals("$case", setOf(NTFY), state.declinedDistributors)
            assertEquals("$case", case.expected != null, state.on)
            case.expected?.let { assertEquals("$case", it, state.transport) }
            assertNull("$case", registrar.request.value)
        }
    }

    @Test
    fun `should treat an approved package whose signing certificate changed as unapproved`() = test {
        // Given
        gateway.saved = null
        playServices = PlayServicesStatus.READY
        gateway.certificates[NTFY] = "another-certificate"
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertFalse(store.read().on)
        assertTrue(gateway.calls.none { it == "register" || it.startsWith("select") })
        assertEquals(NTFY, registrar.request.value?.packageName)
    }

    @Test
    fun `should never ask at Standard with Google`() = test {
        store.clear()
        playServices = PlayServicesStatus.READY
        val registrar = registrar()

        registrar.moveTo(PrivacyLevel.STANDARD)

        assertEquals(PushTransportKind.FCM, store.read().transport)
        assertNull(registrar.request.value)
    }

    @Test
    fun `should ask at Standard without Google`() = test {
        store.clear()
        playServices = PlayServicesStatus.GONE
        val registrar = registrar()

        registrar.moveTo(PrivacyLevel.STANDARD)

        assertFalse(store.read().on)
        assertEquals(NTFY, registrar.request.value?.packageName)
    }

    @Test
    fun `should move to Google by itself when the distributor is removed at the Medium level`() = test {
        // Given - registered through the distributor, and the app is removed while no connection is up
        level = PrivacyLevel.TOR
        registeredViaUnifiedPush()
        markInstallTokenReplaced()
        playServices = PlayServicesStatus.READY
        gateway.installed = emptyList()

        // When
        registrar().syncOnConnection()

        // Then
        assertEquals("fcm", control.sent.single { it.type == PUSH_REGISTER }.members.getString("platform"))
        val state = store.read()
        assertEquals(PushTransportKind.FCM, state.transport)
        assertFalse(state.distributorLost)
    }

    @Test
    fun `should move to the approved distributor when it is installed while the app runs`() = test {
        // Given - the Medium level on Google, no distributor yet
        level = PrivacyLevel.TOR
        playServices = PlayServicesStatus.READY
        gateway.installed = emptyList()
        gateway.saved = null
        distributorAnswers()
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        assertEquals(PushTransportKind.FCM, store.read().transport)

        gateway.calls.clear()

        // When
        gateway.installed = listOf(NTFY)
        gateway.distributorsChanged.tryEmit(Unit)
        advanceUntilIdle()

        // Then
        assertEquals(PushTransportKind.UNIFIED_PUSH, store.read().transport)
    }

    @Test
    fun `should unregister and register nothing when the distributor is removed and Google is out`() = test {
        // Given
        level = PrivacyLevel.TOR
        registeredViaUnifiedPush()
        gateway.installed = emptyList()
        val registrar = registrar()

        // When
        registrar.syncOnConnection()
        control.sent.clear()
        registrar.syncOnConnection()

        // Then
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(store.read().on)
        assertEquals("Firebase is never contacted", emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should decline a distributor that reports Nyx unregistered while it stays installed, fall back to Google, and not ask it again`() = test {
        // Given - Medium level, Google works, and the push app answers every registration with UNREGISTERED
        playServices = PlayServicesStatus.READY
        markInstallTokenReplaced()
        gateway.onRegister = { _ -> wakeHandler.onDistributorLost() }
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        registrar.syncOnConnection()
        registrar.syncOnConnection()

        // Then - asked once, then Google
        assertTrue(gateway.calls.count { it == "register" } <= 1)
        val state = store.read()
        assertEquals(PushTransportKind.FCM, state.transport)
        assertEquals(setOf(NTFY), state.declinedDistributors)
        assertEquals("fcm", control.sent.last { it.type == PUSH_REGISTER }.members.getString("platform"))
    }

    @Test
    fun `should use a declined distributor again once it was removed and installed anew`() = test {
        // Given
        playServices = PlayServicesStatus.READY
        store.update { it.copy(declinedDistributors = setOf(NTFY)) }
        distributorAnswers()
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)
        assertEquals(PushTransportKind.FCM, store.read().transport)

        // When - removed, then installed again
        gateway.installed = emptyList()
        registrar.selectTransport()
        gateway.installed = listOf(NTFY)
        registrar.selectTransport()
        advanceUntilIdle()

        // Then
        assertEquals(emptySet<String>(), store.read().declinedDistributors)
        assertEquals(PushTransportKind.UNIFIED_PUSH, store.read().transport)
    }

    @Test
    fun `should decline a distributor that gives no endpoint three connections in a row, and move to Google`() = test {
        // Given
        playServices = PlayServicesStatus.READY
        markInstallTokenReplaced()
        gateway.onRegister = { _ -> }
        level = PrivacyLevel.TOR
        store.update { it.copy(transport = PushTransportKind.UNIFIED_PUSH) }
        val registrar = registrar()

        // When
        repeat(3) { registrar.syncOnConnection() }
        advanceUntilIdle()

        // Then
        assertEquals(setOf(NTFY), store.read().declinedDistributors)
        assertEquals(PushTransportKind.FCM, store.read().transport)
    }

    @Test
    fun `should select nothing and send nothing at Maximum when a push app is installed while the app runs`() = test {
        // Given
        level = PrivacyLevel.MAXIMUM
        gateway.installed = emptyList()
        gateway.saved = null
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        gateway.calls.clear()

        // When
        gateway.installed = listOf(NTFY)
        gateway.distributorsChanged.tryEmit(Unit)
        advanceUntilIdle()

        // Then
        assertTrue(gateway.calls.all { it == "unregister" })
        assertEquals(emptyList<Sent>(), control.sent)
        assertFalse(store.read().on)
    }

    // a distributor that does not answer

    @Test
    fun `should ask a distributor that answers with a failure once, not again and again`() = test {
        // Given - NextPush not logged in to its server: it answers every REGISTER with REGISTRATION_FAILED
        gateway.onRegister = { _ -> }

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals(1, gateway.calls.count { it == "register" })
        assertEquals(emptyList<Sent>(), control.sent)
        assertTrue("the registration stays owed to a later connection", store.read().pendingRegister)
    }

    @Test
    fun `should ask a distributor whose endpoint has no usable keys once, not again and again`() = test {
        // Given
        gateway.onRegister = { _ -> wakeHandler.onNewEndpoint("https://push.example/up/1", null, null) }

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals(1, gateway.calls.count { it == "register" })
        assertEquals(emptyList<Sent>(), control.sent)
    }

    @Test
    fun `should ask the failing distributor once more at each later connection`() = test {
        // Given
        gateway.onRegister = { _ -> }
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // When
        registrar.syncOnConnection()
        advanceUntilIdle()

        // Then
        assertEquals(2, gateway.calls.count { it == "register" })
    }

    @Test
    fun `should keep the Google registration working while unifiedpush is not registered, and say the move is not finished`() = test {
        // Given - Google registered; a push app that was never opened answers nothing
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        tokenClient.current = "token-0"
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - Google's wakes still post (PushWakeHandlerTest), its token and key stay
        val state = store.read()
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.transport)
        assertEquals(PushTransportKind.FCM, state.previousTransport)
        assertEquals(DevicePushKeySlot.A, state.currentKey)
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should end the move once the new registration is ACKed and the old token is deleted`() = test {
        // Given
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        tokenClient.current = "token-0"
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }
        distributorAnswers()

        // When
        registrar().moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertNull(store.read().previousTransport)
        assertNull(tokenClient.current)
    }

    @Test
    fun `should keep the move open while the old token cannot be deleted`() = test {
        // Given
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        markInstallTokenReplaced()
        tokenClient.current = "token-0"
        tokenClient.deleteFailure = java.io.IOException("offline")
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }
        distributorAnswers()
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then - registered, but Google may still hold the token
        assertEquals(DAY, store.read().registeredDay)
        assertEquals(PushTransportKind.FCM, store.read().previousTransport)

        // When - Firebase answers at the next connection
        tokenClient.deleteFailure = null
        registrar.syncOnConnection()

        // Then
        assertNull(store.read().previousTransport)
    }

    @Test
    fun `should keep the distributor working while a move back to Google is not registered`() = test {
        // Given - UnifiedPush registered; the mediator lists no push on this connection, so Google cannot register yet
        registeredViaUnifiedPush()
        markInstallTokenReplaced()
        playServices = PlayServicesStatus.READY
        control.listsPush = false

        // When
        registrar().moveTo(PrivacyLevel.STANDARD)
        advanceUntilIdle()

        // Then
        val state = store.read()
        assertEquals(PushTransportKind.FCM, state.transport)
        assertEquals(PushTransportKind.UNIFIED_PUSH, state.previousTransport)
        assertEquals(DevicePushKeySlot.A, state.currentKey)
        assertFalse("the distributor registration stays", gateway.calls.contains("unregister"))
    }

    @Test
    fun `should forget the previous transport when turned off`() = test {
        // Given
        registeredViaUnifiedPush()
        store.update { it.copy(previousTransport = PushTransportKind.FCM) }

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        assertNull(store.read().previousTransport)
    }

    @Test
    fun `should not mistake a move that was undone for an old registration`() = test {
        // Given - Google registered, moved to UnifiedPush, and back before anything was ACKed
        playServices = PlayServicesStatus.READY
        keystore.importDeviceKey(DevicePushKeySlot.A.alias, ByteArray(32) { 9 })
        store.update {
            it.copy(token = "token-0", firebaseContacted = true, currentKey = DevicePushKeySlot.A, registeredDay = DAY, registeredWakes = setOf(PushWakeType.MESSAGE))
        }
        val registrar = registrar()
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        assertEquals(PushTransportKind.FCM, store.read().previousTransport)

        // When
        registrar.moveTo(PrivacyLevel.STANDARD)

        // Then - the selected transport is the one the old row belongs to
        assertNull(store.read().previousTransport)
    }

    @Test
    fun `should send the unregister owed from off before the first registration of a transport chosen after it`() = test {
        // Given - turned off while no connection was up, so push-unregister "*" is owed
        registeredViaUnifiedPush()
        val registrar = registrar()
        control.listsPush = false
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()
        assertTrue(store.read().pendingUnregister)
        control.listsPush = true
        distributorAnswers()

        // When - UnifiedPush is chosen again before a connection took the unregister
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals(listOf(PUSH_UNREGISTER, PUSH_REGISTER), control.sent.map { it.type })
        assertEquals("*", control.sent.first().members.getString("platform"))
        assertFalse(store.read().pendingUnregister)
        assertNull(store.read().previousTransport)
    }

    @Test
    fun `should keep the unregister owed from off while the new transport cannot register`() = test {
        // Given
        registeredViaUnifiedPush()
        val registrar = registrar()
        control.listsPush = false
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // When - UnifiedPush is chosen, a connection without push/1 comes, and the mediator then lists it but no endpoint arrives
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        assertTrue(store.read().pendingUnregister)
        control.listsPush = true
        registrar.syncOnConnection()
        advanceUntilIdle()

        // Then - the row of the old registration is taken away although the distributor stays silent
        assertEquals(PUSH_UNREGISTER, control.sent.first().type)
        assertFalse(store.read().pendingUnregister)
    }

    // off and logout

    @Test
    fun `should unregister everything and delete the distributor registration and both keys when turned off`() = test {
        // Given
        registeredViaUnifiedPush()
        keystore.importDeviceKey(DevicePushKeySlot.B.alias, ByteArray(32))

        // When
        registrar().moveTo(PrivacyLevel.MAXIMUM)
        advanceUntilIdle()

        // Then
        val frame = control.sent.single()
        assertEquals(PUSH_UNREGISTER, frame.type)
        assertEquals("*", frame.members.getString("platform"))
        assertTrue(gateway.calls.contains("unregister"))
        assertTrue(keystore.importedKeys.isEmpty())
        assertEquals("Firebase is never contacted", emptyList<String>(), tokenClient.calls)
        val state = store.read()
        assertFalse(state.on)
        assertNull(state.token)
        assertNull(state.webPush)
    }

    @Test
    fun `should unregister everything at logout and delete the distributor registration, the keys and the state`() = test {
        // Given
        registeredViaUnifiedPush()

        // When
        registrar().removeRegistration()

        // Then
        assertEquals("*", control.sent.single().members.getString("platform"))
        assertTrue(gateway.calls.contains("unregister"))
        assertTrue(keystore.importedKeys.isEmpty())
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should register the next account through the distributor at the Medium level after a logout from UnifiedPush`() = test {
        // Given
        registeredViaUnifiedPush()
        val registrar = registrar()
        registrar.removeRegistration()
        control.sent.clear()
        approve()
        distributorAnswers()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()

        // Then
        assertEquals("unifiedpush", control.sent.single { it.type == PUSH_REGISTER }.members.getString("platform"))
        assertEquals(emptyList<String>(), tokenClient.calls)
    }

    @Test
    fun `should leave a logout from Google on Google`() = test {
        // Given
        store.update { it.copy(token = "token-0", firebaseContacted = true, registeredDay = DAY) }
        tokenClient.current = "token-0"

        // When
        registrar().removeRegistration()

        // Then
        assertEquals(PushState(), store.read())
    }

    @Test
    fun `should owe the token deletion when a logout cannot delete the token`() = test {
        // Given - Firebase may hold a token from an earlier choice of Google, and cannot be reached
        registeredViaUnifiedPush()
        store.update { it.copy(firebaseContacted = true) }
        tokenClient.deleteFailure = java.io.IOException("offline")

        // When
        registrar().removeRegistration()

        // Then
        assertTrue(store.read().pendingLogoutCleanUp)
    }

    // redaction

    @Test
    fun `should log neither the endpoint, nor the keys, nor the VAPID key`() = test {
        // Given
        distributorAnswers()
        val registrar = registrar()

        // When
        registrar.moveTo(PrivacyLevel.TOR)
        advanceUntilIdle()
        registrar.removeRegistration()

        // Then
        val sentKeys = control.sent.mapNotNull { it.members.optString("push_key").takeIf(String::isNotEmpty) }
        val secrets = listOf("push.example", P256DH, AUTH, VAPID) + sentKeys
        val logged = ShadowLog.getLogs().joinToString("\n") { it.msg }
        secrets.forEach { secret -> assertFalse("logged $secret", logged.contains(secret)) }
        assertNotNull(sentKeys.firstOrNull())
    }

    private companion object {
        const val PUSH_REGISTER = "https://didcomm.org/navia/1.0/push-register"
        const val PUSH_UNREGISTER = "https://didcomm.org/navia/1.0/push-unregister"
        const val NTFY = "io.heckel.ntfy"
        const val DAY = 20_366L

        /** 65 bytes and 16 bytes, and the mediator's VAPID key, in base64url without padding. */
        val P256DH = "B" + "p".repeat(86)
        val AUTH = "a".repeat(22)
        val VAPID = "B" + "v".repeat(86)
        val OTHER_VAPID = "B" + "w".repeat(86)
    }
}
