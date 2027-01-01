package com.nyx.nyxchat.data.navia

import android.util.Log
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.navia.ForeignMediatorException
import com.nyx.nyxchat.data.ratchet.InitReason
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.ratchet.RatchetSealer
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.RatchetWire
import com.nyx.nyxchat.data.storage.AndroidAppDirs
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.openWithTestKeys
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.util.RecordingDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.stubbing.Answer
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import uniffi.navia_core.DidComInterface
import uniffi.navia_core.DidCommException
import uniffi.navia_core.DidCommMessage
import uniffi.navia_core.KeyValue
import uniffi.navia_core.PackedFrame
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/**
 * Unit tests for [NaviaManager]'s threading contract: every call into Navia (and the Keystore
 * seed derivation behind `initialize`) runs on the injected IO dispatcher, never on the caller's.
 * Without it, the native library load, the runtime construction, the Keystore derivation and
 * `destroy()` ran on whichever thread called first (Main, from a ViewModel) and the app hit an ANR.
 *
 * How it is observed:
 *  - [RecordingDispatcher] wraps a test dispatcher and flags, on its thread, the stretch while
 *    one of its blocks is running. Every recorded call carries that flag, so a call that ran on
 *    the caller's dispatcher shows up as `onIo = false`. The first test checks that the flag
 *    tells the two apart.
 *  - `DidComInterface` is the UniFFI class, and constructing it loads the native library. Mockito's
 *    `mockConstruction` swaps each construction for a mock whose default answer records the call
 *    and returns a canned result, or runs a per-test suspending behaviour from [behaviours].
 *    Construction mocking is thread-local, which is why both dispatchers share the test thread's
 *    scheduler instead of hopping to a real pool.
 *
 * The same fakes pin the lifecycle of `initialize`: the Keystore-derived seed comes back as a
 * non-zero array the test keeps a reference to, so it can check the manager wiped it, and every
 * interface a failed or cancelled attempt constructed has to be destroyed, since each one owns a
 * tokio runtime.
 *
 * Robolectric supplies the real org.json that `packMessage` parses with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NaviaManagerTest {

    private val scheduler = TestCoroutineScheduler()
    private val callerDispatcher = StandardTestDispatcher(scheduler, name = "caller")
    private val io = RecordingDispatcher(StandardTestDispatcher(scheduler, name = "navia-io"))

    /** Every call the manager made into Navia or the Keystore, in order. */
    private val calls = mutableListOf<NaviaCall>()

    /** Replaces the canned result of the Navia method with this JVM name. */
    private val behaviours = mutableMapOf<String, suspend () -> Any?>()

    /** Thrown by a read of the whistle registry when set. */
    private var registryFailure: DidCommException? = null

    /** The DIDs the fake whistle registry holds; an entry sits under [NaviaManager.whistleAccountKey] of its DID. */
    private val whistleAccounts = mutableSetOf<String>()
    private val mailboxAccounts = mutableSetOf<String>()

    /** Thrown by `destroy()` when set. */
    private var destroyFailure: RuntimeException? = null

    /** Run inside `destroy()` when set, while `close()` still holds the interface published. */
    private var onDestroy: (() -> Unit)? = null

    /** Every seed the fake Keystore handed out, by reference, so a test can see it wiped. */
    private val derivedSeeds = mutableListOf<ByteArray>()

    /** A copy of the seed each `open()` call received, taken while the call was running. */
    private val seedsSeenByOpen = mutableListOf<ByteArray>()

    private lateinit var construction: MockedConstruction<DidComInterface>

    /** The key gate of a session the user unlocked; the tests of the gate close it. */
    private val keyGate: KeyGate = Mockito.spy(KeyGate()).openWithTestKeys()

    /** Run inside each `DidComInterface` construction when set. */
    private var onConstruct: (() -> Unit)? = null

    @Before
    fun setUp() {
        // The seed is read from the key gate at each open; the real read runs, and its copy is kept
        // by reference so a test can see it wiped. A refused read is not recorded.
        doAnswer {
            (it.callRealMethod() as ByteArray).also { seed ->
                calls += NaviaCall(SEED_READ, io.isRunningHere)
                derivedSeeds += seed
            }
        }.whenever(keyGate).naviaSeed()
        construction = Mockito.mockConstruction(
            DidComInterface::class.java,
            Mockito.withSettings().defaultAnswer(Answer<Any?> { invocation -> answer(invocation) }),
        ) { _, _ ->
            calls += NaviaCall(CONSTRUCTOR, io.isRunningHere)
            onConstruct?.invoke()
        }
    }

    @After
    fun tearDown() {
        construction.close()
    }

    private fun manager(origin: String? = MEDIATOR_ORIGIN) = NaviaManager(AndroidAppDirs(RuntimeEnvironment.getApplication()), io, keyGate, MediatorOriginConfig(origin))

    private suspend fun initializedManager(): NaviaManager = manager().also {
        it.initialize()
        calls.clear()
    }

    // the instrument

    @Test
    fun `the recorder flags only blocks the injected dispatcher runs`() = runTest(callerDispatcher) {
        assertFalse(io.isRunningHere)

        withContext(io) { assertTrue(io.isRunningHere) }

        assertFalse(io.isRunningHere)
    }

    // initialize / close

    @Test
    fun `initialize loads Navia, derives the seed and opens the database on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = manager()

        manager.initialize()

        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open"), calls.map { it.name })
        assertAllOnIo()
        assertTrue(manager.isInitialized())
    }

    @Test
    fun `a first operation on a cold manager initializes on the injected dispatcher before calling Navia`() = runTest(callerDispatcher) {
        val manager = manager()

        manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID)

        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open", "packRouted"), calls.map { it.name })
        assertAllOnIo()
    }

    @Test
    fun `close destroys the interface on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.close()

        assertEquals(listOf("destroy"), calls.map { it.name })
        assertAllOnIo()
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `close still swallows a failing destroy and resets the state`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        destroyFailure = IllegalStateException("already destroyed")

        manager.close()

        assertAllOnIo()
        assertFalse(manager.isInitialized())
    }

    // operations

    @Test
    fun `generateDid calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val did = manager.generateDid(SERVICE_ENDPOINT, listOf(ROUTING_KEY))

        assertEquals(GENERATED_DID, did)
        assertOnlyCallOnIo("generateDid")
    }

    @Test
    fun `packRouted calls Navia on the injected dispatcher and hands back the frame with its forward id`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val routed = manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID)

        assertEquals(RoutedFrame(PACKED, ACK_ID), routed)
        assertOnlyCallOnIo("packRouted")
    }

    @Test
    fun `packDirect calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val packed = manager.packDirect(PLAINTEXT, OWN_DID, PEER_DID)

        assertEquals(PACKED, packed)
        assertOnlyCallOnIo("packDirect")
    }

    // the whistle guard

    @Test
    fun `a DID made as a whistle account is recorded and never packs on the main socket`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val did = manager.generateWhistleDid(SERVICE_ENDPOINT, listOf(ROUTING_KEY))
        whistleAccounts += did
        val inserts = calls.filter { it.name == "insert" }
        assertEquals(1, inserts.size)
        assertEquals(NaviaManager.WHISTLE_ACCOUNTS, inserts.single().args[0])
        // Under a digest of the DID: the DID itself is no storage key for Navia, and the DID stays in the value
        assertEquals(NaviaManager.whistleAccountKey(did), inserts.single().args[1])
        assertTrue((inserts.single().args[2] as String).contains(did))
        calls.clear()

        val refusals = listOf(
            failureOf { manager.packDirect(PLAINTEXT, did, PEER_DID) },
            failureOf { manager.packDirectIfOpen(PLAINTEXT, did, PEER_DID) },
            failureOf { manager.packSelfProbeIfOpen(PING, did) },
        )

        refusals.forEachIndexed { i, it -> assertTrue("expected the guard $i, got $it", it is WhistleDidOnMainSocketException) }
        assertTrue("nothing reached Navia's pack", calls.none { it.name.startsWith("pack") })
    }

    @Test
    fun `a DID made as a mailbox account is recorded and sends no direct frame on the main socket and is no whistle`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val did = manager.generateMailboxDid(SERVICE_ENDPOINT, listOf(ROUTING_KEY))
        mailboxAccounts += did
        val inserts = calls.filter { it.name == "insert" }
        assertEquals(NaviaManager.MAILBOX_ACCOUNTS, inserts.single().args[0])
        assertEquals(NaviaManager.whistleAccountKey(did), inserts.single().args[1])
        calls.clear()

        val refusals = listOf(
            failureOf { manager.packDirect(PLAINTEXT, did, PEER_DID) },
            failureOf { manager.packDirectIfOpen(PLAINTEXT, did, PEER_DID) },
            failureOf { manager.packSelfProbeIfOpen(PING, did) },
        )

        refusals.forEachIndexed { i, it -> assertTrue("expected the guard $i, got $it", it is WhistleDidOnMainSocketException) }
        assertTrue(manager.isMailboxDid(did))
        assertFalse(manager.isWhistleDid(did))
        assertTrue("nothing reached Navia's pack", calls.none { it.name.startsWith("pack") })
    }

    @Test
    fun `the registry key of a DID is a digest Navia accepts, however long the DID is`() {
        val longDid = "did:peer:2." + "Vz6Mk:".repeat(80)
        val key = NaviaManager.whistleAccountKey(longDid)

        assertEquals(64, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(key, NaviaManager.whistleAccountKey(longDid))
        assertFalse(key == NaviaManager.whistleAccountKey("$longDid."))
    }

    @Test
    fun `an absent registry entry reads as no whistle, as Navia answers it with an empty value`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        whistleAccounts += PEER_DID

        assertTrue(manager.isWhistleDid(PEER_DID))
        assertFalse(manager.isWhistleDidIfOpen(OWN_DID))
        assertFalse(manager.whistleEstablished(OWN_DID))
    }

    @Test
    fun `an account the registry does not hold is no whistle and may pack on the main socket`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        assertFalse(manager.isWhistleDid(OWN_DID))
        assertEquals(RoutedFrame(PACKED, ACK_ID), manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID))
    }

    @Test
    fun `a registry that cannot be read refuses the pack instead of reading as no whistle`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        registryFailure = DidCommException.DatabaseException("Database error: store is locked")

        val thrown = failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) }

        assertTrue("expected the store error, got $thrown", thrown is DidCommException.DatabaseException)
        assertTrue("nothing reached Navia's pack", calls.none { it.name.startsWith("pack") })
    }

    @Test
    fun `a whistle pack from a DID that is no whistle account is refused`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val thrown = failureOf { manager.packWhistleRouted(PLAINTEXT, OWN_DID, PEER_DID) }

        assertTrue("expected IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
        assertTrue("nothing reached Navia's pack", calls.none { it.name.startsWith("pack") })
    }

    @Test
    fun `a whistle pack from a whistle account leaves as a WhistlePacked, never as a RoutedFrame`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        whistleAccounts += OWN_DID

        val packed = manager.packWhistleRouted(PLAINTEXT, OWN_DID, PEER_DID)

        assertEquals(OWN_DID, packed.whistleDid)
        assertEquals(ACK_ID, packed.ackId)
        assertEquals(PACKED.length, packed.length)
        assertFalse("the frame text must not show in the string form", packed.toString().contains(PACKED))
    }

    @Test
    fun `packRouted refuses a recipient whose DID names another mediator, and hands nothing back`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        behaviours["packRouted"] = { PackedFrame(PACKED, ACK_ID, "https://evil.example.org") }

        val thrown = failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) }

        assertTrue("expected ForeignMediatorException, got $thrown", thrown is ForeignMediatorException)
        assertFalse("the refusal must not name the endpoint", thrown!!.message.orEmpty().contains("evil"))
    }

    @Test
    fun `packRouted compares the endpoint's origin, not its text`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val refused = listOf(
            "http://mediator.example.org",
            "https://mediator.example.org:8443",
            "https://mediator.example.org.evil.example",
            "https://mediator.example.org@evil.example",
            "https://mediator.example.org?next=evil",
            "wss://mediator.example.org:8443/ws",
            "mediator.example.org",
            "",
        )
        for (endpoint in refused) {
            behaviours["packRouted"] = { PackedFrame(PACKED, ACK_ID, endpoint) }
            val thrown = failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) }
            assertTrue("$endpoint must be refused, got $thrown", thrown is ForeignMediatorException)
        }

        // The same origin in each form a DID's endpoint takes: the apps' https origin, and the
        // organisation gateway's socket URL
        for (endpoint in listOf("HTTPS://Mediator.Example.org:443", "wss://mediator.example.org/ws", "https://mediator.example.org/path")) {
            behaviours["packRouted"] = { PackedFrame(PACKED, ACK_ID, endpoint) }
            assertEquals(endpoint, RoutedFrame(PACKED, ACK_ID), manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID))
        }
    }

    @Test
    fun `packRouted refuses every recipient when the build has no mediator origin`() = runTest(callerDispatcher) {
        val manager = manager(origin = null)
        manager.initialize()

        val thrown = failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) }

        assertTrue("expected ForeignMediatorException, got $thrown", thrown is ForeignMediatorException)
    }

    @Test
    fun `packRouted passes an object body to Navia as its JSON text, id and all`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val replyBody = """{"text":"yes","reply_to":{"id":"m-0","from":"did:peer:2.peer","kind":"text","text":"coffee?"}}"""
        val plaintext = org.json.JSONObject().apply {
            put("id", "m-2")
            put("type", "https://example.org/protocols/basic/1.0/message")
            put("body", org.json.JSONObject(replyBody))
        }.toString()

        manager.packRouted(plaintext, OWN_DID, PEER_DID)

        val sent = calls.single { it.name == "packRouted" }.args.first() as DidCommMessage
        assertEquals("m-2", sent.id)
        assertEquals(replyBody, org.json.JSONObject(sent.body).toString())
        assertTrue(sent.body.trimStart().startsWith("{"))
    }

    /** A manager whose peer packs go through a [RatchetSealer] over [service]. */
    private suspend fun sealedManager(service: RatchetService, devices: DeviceDao = mock()): NaviaManager {
        // No pair here is a group DID of ours and its group's admin
        whenever(service.recordsAsAdmin(any(), any())).thenReturn(false)
        return NaviaManager(
            AndroidAppDirs(RuntimeEnvironment.getApplication()),
            io,
            keyGate,
            MediatorOriginConfig(MEDIATOR_ORIGIN),
            dagger.Lazy { RatchetSealer(dagger.Lazy { service }, DeviceDirectory(devices)) },
        )
    }

    @Test
    fun `a pack from our root goes out under the DID a linked device speaks as, on that DID's session`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        whenever(service.encrypt(any(), any(), any())).thenReturn("sealed".toByteArray())
        val devices: DeviceDao = mock()
        whenever(devices.thisDeviceOf(OWN_DID)).thenReturn(LINKED_DID)
        val manager = sealedManager(service, devices)
        manager.initialize()
        calls.clear()

        manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID)
        manager.packRoutedIfOpen(PLAINTEXT, OWN_DID, PEER_DID)

        verify(service, times(2)).encrypt(eq(LINKED_DID), eq(PEER_DID), any())
        val packed = calls.filter { it.name == "packRouted" }
        assertEquals(listOf(LINKED_DID, LINKED_DID), packed.map { (it.args.first() as DidCommMessage).from })
        assertEquals(listOf(LINKED_DID, LINKED_DID), packed.map { it.args[1] })
    }

    @Test
    fun `packRouted and packRoutedIfOpen hand Navia the ratchet message, not the plaintext`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        whenever(service.encrypt(any(), any(), any())).thenReturn("sealed".toByteArray())
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()

        manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID)
        manager.packRoutedIfOpen(PLAINTEXT, OWN_DID, PEER_DID)

        val sent = calls.filter { it.name == "packRouted" }.map { it.args.first() as DidCommMessage }
        assertEquals(2, sent.size)
        for (message in sent) {
            assertEquals(RatchetWire.TYPE_MSG, message.msgType)
            assertEquals("sealed", String(RatchetWire.ctOf(message.body)!!))
            assertNotEquals("the outer id is random, not the message's", "m-1", message.id)
            assertFalse("the text stays inside the ciphertext", message.body.contains("hi"))
        }
        // The inner message keeps its own id, type and body, and goes to the engine, not to Navia
        val inner = argumentCaptor<ByteArray>()
        verify(service, times(2)).encrypt(eq(OWN_DID), eq(PEER_DID), inner.capture())
        val plain = RatchetWire.parseInner(inner.firstValue)!!
        assertEquals("m-1", plain.id)
        assertEquals("https://didcomm.org/basicmessage/2.0/message", plain.type)
        // A send that names no time of writing leaves the receiver to stamp it with the mediator's
        assertNull(plain.sentAt)
    }

    @Test
    fun `packRouted puts the time a resend names into the inner message and nowhere outside it`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        whenever(service.encrypt(any(), any(), any())).thenReturn("sealed".toByteArray())
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()
        val envelope = org.json.JSONObject(PLAINTEXT).put("sent_at", 1_700_000_000_000L).toString()

        manager.packRouted(envelope, OWN_DID, PEER_DID)

        val inner = argumentCaptor<ByteArray>()
        verify(service).encrypt(eq(OWN_DID), eq(PEER_DID), inner.capture())
        assertEquals(1_700_000_000_000L, RatchetWire.parseInner(inner.firstValue)!!.sentAt)
        val sent = calls.single { it.name == "packRouted" }.args.first() as DidCommMessage
        assertFalse("the time stays inside the ciphertext", sent.body.contains("1700000000000"))
    }

    @Test
    fun `a bare type leaves through packRouted unsealed`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()
        val init = org.json.JSONObject().put("id", "i-1").put("type", RatchetWire.TYPE_INIT).put("body", "{}").toString()

        manager.packRouted(init, OWN_DID, PEER_DID)

        val sent = calls.single { it.name == "packRouted" }.args.first() as DidCommMessage
        assertEquals(RatchetWire.TYPE_INIT, sent.msgType)
        verify(service, never()).encrypt(any(), any(), any())
    }

    @Test
    fun `the self probe leaves unsealed, from and to the one DID`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()
        val ping = org.json.JSONObject().put("id", "p-1").put("type", "https://didcomm.org/trust-ping/2.0/ping")
            .put("body", org.json.JSONObject().put("response_requested", false)).toString()

        manager.packSelfProbeIfOpen(ping, OWN_DID)

        val call = calls.single { it.name == "packRouted" }
        val sent = call.args.first() as DidCommMessage
        assertEquals("https://didcomm.org/trust-ping/2.0/ping", sent.msgType)
        assertEquals(OWN_DID, call.args[1])
        assertEquals(OWN_DID, call.args[2])
        verify(service, never()).encrypt(any(), any(), any())
    }

    @Test
    fun `the self probe refuses anything but a trust-ping, so no peer message leaves bare through it`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()

        val thrown = failureOf { manager.packSelfProbeIfOpen(PLAINTEXT, OWN_DID) }

        assertTrue("expected IllegalArgumentException, got $thrown", thrown is IllegalArgumentException)
        assertTrue(calls.none { it.name == "packRouted" })
        verify(service, never()).encrypt(any(), any(), any())
    }

    @Test
    fun `a pack for a pair with no session reaches Navia not at all`() = runTest(callerDispatcher) {
        val service: RatchetService = mock()
        whenever(service.encrypt(any(), any(), any())).thenAnswer { throw RatchetNoSessionException() }
        val manager = sealedManager(service)
        manager.initialize()
        calls.clear()

        val thrown = failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) }

        assertTrue("expected RatchetNoSessionException, got $thrown", thrown is RatchetNoSessionException)
        assertTrue(calls.none { it.name == "packRouted" })
        verify(service).requestReset(OWN_DID, PEER_DID, InitReason.NEW, null)
    }

    @Test
    fun `unpack is not a lazy operation, so a cold manager does not open for it`() = runTest(callerDispatcher) {
        val manager = manager()

        val thrown = failureOf { manager.unpackIfOpen(PACKED) }

        assertTrue("expected NaviaClosedException, got $thrown", thrown is NaviaClosedException)
        assertEquals(emptyList<String>(), calls.map { it.name })
    }

    @Test
    fun `insert calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.insert(CATEGORY, KEY, STORED_VALUE)

        assertOnlyCallOnIo("insert")
    }

    @Test
    fun `get calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val value = manager.get(CATEGORY, KEY)

        assertEquals(STORED_VALUE, value)
        assertOnlyCallOnIo("get")
    }

    @Test
    fun `update calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.update(CATEGORY, KEY, STORED_VALUE)

        assertOnlyCallOnIo("update")
    }

    @Test
    fun `remove calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.remove(CATEGORY, KEY)

        assertOnlyCallOnIo("remove")
    }

    @Test
    fun `insertBatch calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.insertBatch(CATEGORY, listOf(KEY to STORED_VALUE))

        assertOnlyCallOnIo("insertBatch")
    }

    @Test
    fun `getBatch calls Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        val values = manager.getBatch(CATEGORY, listOf(KEY))

        assertEquals(mapOf(KEY to STORED_VALUE), values)
        assertOnlyCallOnIo("getBatch")
    }

    // operations that never open Navia

    /** Runs the seven `IfOpen` operations and returns what each one threw, in order. */
    private suspend fun ifOpenFailures(manager: NaviaManager): List<Throwable?> = listOf(
        failureOf { manager.packRoutedIfOpen(PLAINTEXT, OWN_DID, PEER_DID) },
        failureOf { manager.packDirectIfOpen(PLAINTEXT, OWN_DID, PEER_DID) },
        failureOf { manager.unpackIfOpen(PACKED) },
        failureOf { manager.getIfOpen(CATEGORY, KEY) },
        failureOf { manager.insertIfOpen(CATEGORY, KEY, STORED_VALUE) },
        failureOf { manager.updateIfOpen(CATEGORY, KEY, STORED_VALUE) },
        failureOf { manager.removeIfOpen(CATEGORY, KEY) },
    )

    @Test
    fun `the IfOpen operations on a cold manager throw NaviaClosedException and never construct, derive or open`() = runTest(callerDispatcher) {
        val manager = manager()

        val failures = ifOpenFailures(manager)

        assertEquals(7, failures.size)
        failures.forEach { assertTrue("expected NaviaClosedException, got $it", it is NaviaClosedException) }
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertTrue(construction.constructed().isEmpty())
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `the IfOpen operations after close throw NaviaClosedException and do not reopen`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        manager.close()
        calls.clear()
        val constructedBefore = construction.constructed().size

        val failures = ifOpenFailures(manager)

        failures.forEach { assertTrue("expected NaviaClosedException, got $it", it is NaviaClosedException) }
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertEquals(constructedBefore, construction.constructed().size)
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `the IfOpen operations on an open manager call Navia on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        assertEquals(RoutedFrame(PACKED, ACK_ID), manager.packRoutedIfOpen(PLAINTEXT, OWN_DID, PEER_DID))
        assertEquals(PACKED, manager.packDirectIfOpen(PLAINTEXT, OWN_DID, PEER_DID))
        assertEquals(UNPACKED, manager.unpackIfOpen(PACKED))
        assertEquals(STORED_VALUE, manager.getIfOpen(CATEGORY, KEY))
        manager.insertIfOpen(CATEGORY, KEY, STORED_VALUE)
        manager.updateIfOpen(CATEGORY, KEY, STORED_VALUE)
        manager.removeIfOpen(CATEGORY, KEY)

        assertEquals(listOf("packRouted", "packDirect", "unpack", "get", "insert", "update", "remove"), calls.map { it.name })
        assertAllOnIo()
        assertEquals(1, construction.constructed().size)
    }

    // deleting the keys of a DID

    @Test
    fun `removeDidKeysIfOpen removes both keys of the DID from the secret category on the injected dispatcher`() = runTest(callerDispatcher) {
        val manager = initializedManager()

        manager.removeDidKeysIfOpen(OWN_DID)

        assertEquals(
            listOf(listOf<Any?>("secret", "$OWN_DID#key-1"), listOf<Any?>("secret", "$OWN_DID#key-2")),
            calls.map { it.args },
        )
        assertEquals(listOf("remove", "remove"), calls.map { it.name })
        assertAllOnIo()
    }

    @Test
    fun `removeDidKeysIfOpen counts a key that is already gone as removed`() = runTest(callerDispatcher) {
        // Given - a deletion a crash cut off after the first key: Askar no longer holds it
        val manager = initializedManager()
        var removals = 0
        behaviours["remove"] = {
            removals++
            if (removals == 1) throw DidCommException.DatabaseException("Invalid state: Entry not found")
            Unit
        }

        // When
        val failure = failureOf { manager.removeDidKeysIfOpen(OWN_DID) }

        // Then - nothing reaches the caller, and the second key is removed too
        assertNull(failure)
        assertEquals(2, removals)
    }

    @Test
    fun `removeDidKeysIfOpen passes any other store failure to the caller and stops`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val original = DidCommException.DatabaseException("Database error: locked")
        behaviours["remove"] = { throw original }

        val failure = failureOf { manager.removeDidKeysIfOpen(OWN_DID) }

        assertReachedCaller("removeDidKeysIfOpen", original, failure)
        assertEquals(listOf("remove"), calls.map { it.name })
    }

    @Test
    fun `removeDidKeysIfOpen on a cold or closed manager throws NaviaClosedException and opens nothing`() = runTest(callerDispatcher) {
        val cold = manager()
        assertTrue(failureOf { cold.removeDidKeysIfOpen(OWN_DID) } is NaviaClosedException)
        assertTrue(construction.constructed().isEmpty())

        val closed = initializedManager()
        closed.close()
        calls.clear()
        assertTrue(failureOf { closed.removeDidKeysIfOpen(OWN_DID) } is NaviaClosedException)
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertFalse(closed.isInitialized())
    }

    @Test
    fun `a call whose interface is destroyed by a concurrent close surfaces as NaviaClosedException`() = runTest(callerDispatcher) {
        // Given - the app lock is closing Navia, and an unpack reaches the interface while
        // destroy() still runs. UniFFI refuses an object whose destroy has begun, and close()
        // unpublishes the interface only once destroy() has returned.
        val manager = initializedManager()
        behaviours["unpack"] = { throw IllegalStateException("DidComInterface object has already been destroyed") }
        var thrown: Throwable? = null
        onDestroy = {
            onDestroy = null
            launch { thrown = failureOf { manager.unpackIfOpen(PACKED) } }
            // Runs the unpack inside destroy(), as a caller on another thread would
            scheduler.runCurrent()
            assertEquals("the unpack did not reach Navia during destroy()", listOf("destroy", "unpack"), calls.map { it.name })
        }

        // When
        manager.close()
        runCurrent()

        // Then
        assertTrue("expected NaviaClosedException, got $thrown", thrown is NaviaClosedException)
        assertEquals(listOf("destroy", "unpack"), calls.map { it.name })
        assertFalse(manager.isInitialized())
    }

    // the key gate

    /** Runs the nine lazy operations, which open Navia on demand, and returns what each one threw. */
    private suspend fun lazyFailures(manager: NaviaManager): List<Throwable?> = listOf(
        failureOf { manager.generateDid(SERVICE_ENDPOINT) },
        failureOf { manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID) },
        failureOf { manager.packDirect(PLAINTEXT, OWN_DID, PEER_DID) },
        failureOf { manager.insert(CATEGORY, KEY, STORED_VALUE) },
        failureOf { manager.get(CATEGORY, KEY) },
        failureOf { manager.update(CATEGORY, KEY, STORED_VALUE) },
        failureOf { manager.remove(CATEGORY, KEY) },
        failureOf { manager.insertBatch(CATEGORY, listOf(KEY to STORED_VALUE)) },
        failureOf { manager.getBatch(CATEGORY, listOf(KEY)) },
    )

    @Test
    fun `initialize with the key gate closed is refused before it constructs, derives or opens, and the refusal is not wrapped`() = runTest(callerDispatcher) {
        // Given - no PIN in this process
        keyGate.close()
        val manager = manager()

        // When
        val thrown = failureOf { manager.initialize() }

        // Then - the gate's own exception, not "Failed to initialize Navia"
        assertTrue("expected KeyGateClosedException, got $thrown", thrown is KeyGateClosedException)
        assertEquals(KeyGate.Site.NAVIA_OPEN, (thrown as KeyGateClosedException).site)
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertTrue(construction.constructed().isEmpty())
        assertFalse(manager.isInitialized())
        assertEquals(1, keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN))
    }

    @Test
    fun `every lazy operation with the key gate closed is refused and opens nothing`() = runTest(callerDispatcher) {
        // Given
        keyGate.close()
        val manager = manager()

        // When
        val failures = lazyFailures(manager)

        // Then
        assertEquals(9, failures.size)
        failures.forEach { assertTrue("expected KeyGateClosedException, got $it", it is KeyGateClosedException) }
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertTrue(construction.constructed().isEmpty())
        assertFalse(manager.isInitialized())
        assertEquals(9, keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN))
    }

    @Test
    fun `a lazy operation after the session close is refused and does not reopen Navia`() = runTest(callerDispatcher) {
        // Given - a session that opened Navia, then closed: the gate shut, then Navia
        val manager = initializedManager()
        keyGate.close()
        manager.close()
        calls.clear()
        val constructedBefore = construction.constructed().size

        // When - a message handler still running after the close reads the store
        val thrown = failureOf { manager.get(CATEGORY, KEY) }

        // Then
        assertTrue("expected KeyGateClosedException, got $thrown", thrown is KeyGateClosedException)
        assertEquals(emptyList<String>(), calls.map { it.name })
        assertEquals(constructedBefore, construction.constructed().size)
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `an open Navia keeps working after the gate closes, until it is closed`() = runTest(callerDispatcher) {
        // Given - the gate closed at the session close, Navia not closed yet
        val manager = initializedManager()
        keyGate.close()

        // When - the socket's ACK and a handler's store read run in that window
        val packed = manager.packDirectIfOpen(PLAINTEXT, OWN_DID, PEER_DID)
        val stored = manager.get(CATEGORY, KEY)

        // Then - what is open stays usable; the gate refuses only a new open
        assertEquals(PACKED, packed)
        assertEquals(STORED_VALUE, stored)
        assertEquals(listOf("packDirect", "get"), calls.map { it.name })
        assertEquals(0, keyGate.refusalCount())
    }

    @Test
    fun `the gate closing between the open check and the seed derivation leaves Navia closed`() = runTest(callerDispatcher) {
        // Given - the gate's own seed read checks the gate again, and a session close lands while
        // the interface is being constructed
        val manager = manager()
        onConstruct = { keyGate.close() }

        // When
        val thrown = failureOf { manager.initialize() }

        // Then - initialize's catch wraps this second refusal, the unpublished interface is
        // destroyed, and Navia stays closed
        assertEquals(RuntimeException::class.java, thrown!!.javaClass)
        assertEquals("Failed to initialize Navia: KeyGateClosedException", thrown.message)
        assertNoCauseAttached(thrown)
        assertEquals(listOf(CONSTRUCTOR, "destroy"), calls.map { it.name })
        assertFalse(manager.isInitialized())
        assertEquals(2, keyGate.checkCount(KeyGate.Site.NAVIA_OPEN))
        assertEquals(1, keyGate.refusalCount(KeyGate.Site.NAVIA_OPEN))
    }

    @Test
    fun `a refused open does not stop the next PIN from opening Navia`() = runTest(callerDispatcher) {
        // Given - refused while closed
        keyGate.close()
        val manager = manager()
        failureOf { manager.initialize() }

        // When - the next PIN loads the keys and opens the gate
        keyGate.load(com.nyx.nyxchat.testKeys())
        keyGate.open()
        manager.initialize()

        // Then
        assertTrue(manager.isInitialized())
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open"), calls.map { it.name })
    }

    @Test
    fun `an IllegalStateException while Navia stays open is not reported as closed`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        behaviours["unpack"] = { throw IllegalStateException("unexpected state") }

        val thrown = failureOf { manager.unpackIfOpen(PACKED) }

        assertTrue("expected IllegalStateException, got $thrown", thrown is IllegalStateException)
        assertFalse("an open Navia was reported closed", thrown is NaviaClosedException)
        assertEquals("unexpected state", thrown!!.message)
        assertTrue(manager.isInitialized())
    }

    // errors

    @Test
    fun `a DidCommException from any operation reaches the caller with its type and message`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        val cases: List<Triple<String, DidCommException, suspend () -> Unit>> = listOf(
            Triple("generateDid", DidCommException.DidGenerationException("DID generation error: resolver")) {
                manager.generateDid(SERVICE_ENDPOINT)
            },
            Triple("packRouted", DidCommException.PackingException("Packing error: unknown recipient")) {
                manager.packRouted(PLAINTEXT, OWN_DID, PEER_DID)
            },
            Triple("packDirect", DidCommException.PackingException("Packing error: unknown recipient")) {
                manager.packDirect(PLAINTEXT, OWN_DID, PEER_DID)
            },
            Triple("unpack", DidCommException.UnpackingException("Unpacking error: Malformed message")) {
                manager.unpackIfOpen(PACKED)
            },
            // NaviaRepositoryImpl turns exactly this message into Success(null).
            Triple("get", DidCommException.DatabaseException("Database error: Item not found")) {
                manager.get(CATEGORY, KEY)
            },
            Triple("insert", DidCommException.DatabaseException("Database error: locked")) {
                manager.insert(CATEGORY, KEY, STORED_VALUE)
            },
            Triple("update", DidCommException.ValidationException("Validation error: empty key")) {
                manager.update(CATEGORY, KEY, STORED_VALUE)
            },
            Triple("remove", DidCommException.GeneralException("General error: Not initialized")) {
                manager.remove(CATEGORY, KEY)
            },
            Triple("insertBatch", DidCommException.DatabaseException("Database error: batch")) {
                manager.insertBatch(CATEGORY, listOf(KEY to STORED_VALUE))
            },
            Triple("getBatch", DidCommException.ParsingException("Parsing error: bad row")) {
                manager.getBatch(CATEGORY, listOf(KEY))
            },
            Triple("get", DidCommException.DatabaseException("Database error: Item not found")) {
                manager.getIfOpen(CATEGORY, KEY)
            },
            Triple("insert", DidCommException.DatabaseException("Database error: duplicate key")) {
                manager.insertIfOpen(CATEGORY, KEY, STORED_VALUE)
            },
            Triple("update", DidCommException.DatabaseException("Database error: Item not found")) {
                manager.updateIfOpen(CATEGORY, KEY, STORED_VALUE)
            },
            Triple("remove", DidCommException.DatabaseException("Database error: locked")) {
                manager.removeIfOpen(CATEGORY, KEY)
            },
        )

        for ((method, failure, call) in cases) {
            behaviours[method] = { throw failure }

            assertReachedCaller(method, failure, failureOf(call))

            behaviours.remove(method)
        }
    }

    @Test
    fun `initialize still wraps a DidCommException from open in a RuntimeException`() = runTest(callerDispatcher) {
        val failure = DidCommException.DatabaseException("Database error: wrong key")
        behaviours["open"] = { throw failure }
        val manager = manager()

        val thrown = failureOf { manager.initialize() }

        assertNotNull(thrown)
        assertEquals(RuntimeException::class.java, thrown!!.javaClass)
        // By type only: Navia's text can quote DIDs, and the message travels on into state
        assertEquals("Failed to initialize Navia: DatabaseException", thrown.message)
        // Navia's error is not attached either: a debug build prints the cause chain unsanitised
        assertNoCauseAttached(thrown)
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `no log line of a failed initialize or close carries Navia's text or a throwable`() = runTest(callerDispatcher) {
        // Given an open and a destroy that fail, each naming a DID
        val did = "did:peer:2.Ez6LSnaviaFailure"
        behaviours["open"] = { throw DidCommException.DatabaseException("Database error: no key for $did") }
        destroyFailure = IllegalStateException("destroy failed for $did")
        ShadowLog.clear()

        // When initialize fails (destroying the unpublished interface) and a later close fails
        failureOf { manager().initialize() }
        behaviours.remove("open")
        initializedManager().close()

        // Then the failures are logged by type only. A debug build prints a throwable
        // unsanitised, so none is attached.
        val errors = ShadowLog.getLogsForTag(NAVIA_MANAGER_TAG).filter { it.type == Log.ERROR }
        val lines = errors.map { it.msg }
        assertTrue("Expected the init failure's type in $lines", lines.contains("Failed to initialize Navia: DatabaseException"))
        assertTrue(
            "Expected the destroy failure's type in $lines",
            lines.contains("Error destroying a Navia interface that did not open: IllegalStateException"),
        )
        assertTrue("Expected the close failure's type in $lines", lines.contains("Error closing Navia: IllegalStateException"))
        assertTrue("Expected no DID in $lines", lines.none { it.contains("did:") })
        assertTrue("Expected no throwable on $errors", errors.all { it.throwable == null })
    }

    // cancellation

    @Test
    fun `cancelling a caller parked in a Navia call propagates CancellationException`() = runTest(callerDispatcher) {
        val manager = initializedManager()
        behaviours["unpack"] = { awaitCancellation() }
        var thrown: Throwable? = null
        val caller = launch {
            try {
                manager.unpackIfOpen(PACKED)
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        runCurrent()
        assertEquals("the caller never reached Navia", listOf("unpack"), calls.map { it.name })

        caller.cancel()
        caller.join()

        assertTrue("expected CancellationException, got $thrown", thrown is CancellationException)
        assertTrue(caller.isCancelled)
    }

    @Test
    fun `cancelling initialize while the database opens propagates CancellationException, not a RuntimeException`() = runTest(callerDispatcher) {
        behaviours["open"] = { awaitCancellation() }
        val manager = manager()
        var thrown: Throwable? = null
        val caller = launch {
            try {
                manager.initialize()
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        runCurrent()
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open"), calls.map { it.name })

        caller.cancel()
        caller.join()

        assertTrue("expected CancellationException, got $thrown", thrown is CancellationException)
        assertFalse(manager.isInitialized())

        // The cancelled attempt released the init mutex, so the next one goes through.
        behaviours.remove("open")
        manager.initialize()
        assertTrue(manager.isInitialized())
    }

    // seed and native lifecycle

    @Test
    fun `initialize wipes the seed once open has it`() = runTest(callerDispatcher) {
        manager().initialize()

        assertSeedHandedToOpenThenWiped()
    }

    @Test
    fun `initialize wipes the seed when open fails`() = runTest(callerDispatcher) {
        behaviours["open"] = { throw DidCommException.DatabaseException("Database error: wrong key") }

        assertNotNull(failureOf { manager().initialize() })

        assertSeedHandedToOpenThenWiped()
    }

    @Test
    fun `a failing open destroys the interface it created and the failure still reaches the caller`() = runTest(callerDispatcher) {
        val failure = DidCommException.DatabaseException("Database error: wrong key")
        behaviours["open"] = { throw failure }
        val manager = manager()

        val thrown = failureOf { manager.initialize() }

        assertEquals(RuntimeException::class.java, thrown!!.javaClass)
        assertEquals("Failed to initialize Navia: DatabaseException", thrown.message)
        assertNoCauseAttached(thrown)
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open", "destroy"), calls.map { it.name })
        assertAllOnIo()
        Mockito.verify(construction.constructed().single()).destroy()
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `cancelling initialize while open is parked destroys the interface and wipes the seed`() = runTest(callerDispatcher) {
        behaviours["open"] = { awaitCancellation() }
        val manager = manager()
        var thrown: Throwable? = null
        val caller = launch {
            try {
                manager.initialize()
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        runCurrent()
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open"), calls.map { it.name })

        caller.cancel()
        caller.join()

        assertTrue("expected CancellationException, got $thrown", thrown is CancellationException)
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open", "destroy"), calls.map { it.name })
        assertAllOnIo()
        Mockito.verify(construction.constructed().single()).destroy()
        assertSeedHandedToOpenThenWiped()
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `a failing seed derivation destroys the interface created before it`() = runTest(callerDispatcher) {
        val failure = java.security.ProviderException("Keystore unavailable")
        doThrow(failure).whenever(keyGate).naviaSeed()
        val manager = manager()

        val thrown = failureOf { manager.initialize() }

        assertEquals(RuntimeException::class.java, thrown!!.javaClass)
        assertEquals("Failed to initialize Navia: ProviderException", thrown.message)
        assertNoCauseAttached(thrown)
        assertEquals(listOf(CONSTRUCTOR, "destroy"), calls.map { it.name })
        Mockito.verify(construction.constructed().single()).destroy()
        assertFalse(manager.isInitialized())
    }

    @Test
    fun `a destroy that fails during cleanup never replaces the open failure`() = runTest(callerDispatcher) {
        val failure = DidCommException.DatabaseException("Database error: wrong key")
        behaviours["open"] = { throw failure }
        destroyFailure = IllegalStateException("already destroyed")

        val thrown = failureOf { manager().initialize() }

        assertEquals(RuntimeException::class.java, thrown!!.javaClass)
        // By type only: Navia's text can quote DIDs, and the message travels on into state
        assertEquals("Failed to initialize Navia: DatabaseException", thrown.message)
        assertNoCauseAttached(thrown)
        assertEquals(listOf(CONSTRUCTOR, SEED_READ, "open", "destroy"), calls.map { it.name })
    }

    /**
     * Default answer of every mocked `DidComInterface`. A UniFFI method is `suspend`, so its last
     * raw argument is the caller's continuation, which a behaviour is started on so that it can
     * suspend (and be cancelled) like the real binding.
     */
    private fun answer(invocation: InvocationOnMock): Any? {
        val name = invocation.method.name

        @Suppress("UNCHECKED_CAST")
        val continuation = invocation.rawArguments.lastOrNull() as? Continuation<Any?>
        if (continuation == null) {
            if (name != "destroy") return Mockito.RETURNS_DEFAULTS.answer(invocation)
            calls += NaviaCall(name, io.isRunningHere)
            onDestroy?.invoke()
            destroyFailure?.let { throw it }
            return null
        }

        // The store as navia's FFI has it: every key is validated first (at most 255 characters of
        // letters, digits, '-' and '_'), and a read of a missing entry answers an empty string.
        val registry = invocation.rawArguments.getOrNull(0) in setOf(NaviaManager.WHISTLE_ACCOUNTS, NaviaManager.MAILBOX_ACCOUNTS)
        if (registry && name in setOf("get", "insert", "update")) {
            val key = invocation.rawArguments[1] as String
            if (key.isEmpty() || key.length > 255 || !key.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
                throw DidCommException.ValidationException("Validation error: invalid storage key")
            }
        }
        // The whistle registry read behind every pack guard is not an operation under test: a DID
        // in [whistleAccounts] reads as a whistle account, any other as an empty string.
        if (name == "get" && registry) {
            registryFailure?.let { throw it }
            val held = if (invocation.rawArguments[0] == NaviaManager.WHISTLE_ACCOUNTS) whistleAccounts else mailboxAccounts
            val did = held.firstOrNull { NaviaManager.whistleAccountKey(it) == invocation.rawArguments[1] }
            return if (did != null) """{"did":"$did","established":false}""" else ""
        }

        calls += NaviaCall(name, io.isRunningHere, invocation.rawArguments.dropLast(1))
        if (name == "open") seedsSeenByOpen += (invocation.rawArguments[1] as ByteArray).copyOf()
        val behaviour = behaviours[name] ?: return cannedResult(name)
        return behaviour.startCoroutineUninterceptedOrReturn(continuation)
    }

    private fun cannedResult(method: String): Any = when (method) {
        "generateDid" -> GENERATED_DID
        "packRouted" -> PackedFrame(PACKED, ACK_ID, MEDIATOR_ORIGIN)
        "packDirect" -> PACKED
        "unpack" -> UNPACKED
        "get" -> STORED_VALUE
        "getBatch" -> listOf(KeyValue(key = KEY, value = STORED_VALUE, metadata = null))
        else -> Unit
    }

    private fun assertAllOnIo() {
        assertTrue("no call reached Navia", calls.isNotEmpty())
        calls.forEach { assertTrue("${it.name} ran on the caller's dispatcher", it.onIo) }
    }

    /**
     * `open()` received the seed intact, and the array the Keystore handed out is all zeros now.
     * The first half keeps a manager that wipes the seed before `open()` from passing.
     */
    private fun assertSeedHandedToOpenThenWiped() {
        assertTrue("open() did not get the derived seed", seedsSeenByOpen.single().contentEquals(fakeSeed()))
        assertTrue("the seed was left on the heap", derivedSeeds.single().all { it == 0.toByte() })
    }

    private fun fakeSeed() = com.nyx.nyxchat.testKeys().naviaSeed()

    private fun assertOnlyCallOnIo(method: String) {
        assertEquals(listOf(method), calls.map { it.name })
        assertAllOnIo()
    }

    private suspend fun failureOf(block: suspend () -> Unit): Throwable? = try {
        block()
        null
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        t
    }

    /**
     * The caller sees the same exception class and message. With assertions on, as in unit tests,
     * kotlinx.coroutines' stack-trace recovery may hand the caller a copy that carries the original
     * as its cause once the exception crosses `withContext`. Release builds hand over the original.
     */
    private fun assertReachedCaller(method: String, original: DidCommException, thrown: Throwable?) {
        assertNotNull("$method swallowed the failure", thrown)
        assertEquals("$method changed the exception type", original.javaClass, thrown!!.javaClass)
        assertEquals("$method changed the message", original.message, thrown.message)
        assertTrue("$method lost the original exception", thrown.causes().any { it === original })
    }

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

    /**
     * Nothing but the wrapping RuntimeException is in the chain. With assertions on, stack-trace
     * recovery may put a copy in front whose cause is the original wrapper; that copy carries the
     * same message, so it is allowed, and the original wrapper must have no cause.
     */
    private fun assertNoCauseAttached(thrown: Throwable) {
        val chain = thrown.causes().toList()
        assertTrue("Expected only the RuntimeException in $chain", chain.all { it.javaClass == RuntimeException::class.java })
        assertTrue("Expected one message in $chain", chain.all { it.message == thrown.message })
    }

    /** One call into Navia or the Keystore; [args] are a Navia method's arguments, its continuation left out. */
    private data class NaviaCall(val name: String, val onIo: Boolean, val args: List<Any?> = emptyList())

    private companion object {
        const val NAVIA_MANAGER_TAG = "NaviaManager"
        const val CONSTRUCTOR = "<init>"
        const val SEED_READ = "naviaSeed"
        const val SEED_SIZE = 32

        val PING: String = org.json.JSONObject().put("id", "p-1").put("type", "https://didcomm.org/trust-ping/2.0/ping")
            .put("body", org.json.JSONObject().put("response_requested", false)).toString()
        const val OWN_DID = "did:peer:2.own"
        const val LINKED_DID = "did:peer:2.linked"
        const val PEER_DID = "did:peer:2.peer"
        const val SERVICE_ENDPOINT = "https://mediator.example/didcomm"
        const val ROUTING_KEY = "did:key:routing#key-1"
        const val GENERATED_DID = "did:peer:2.generated"
        const val PLAINTEXT = """{"id":"m-1","type":"https://didcomm.org/basicmessage/2.0/message","body":"hi"}"""
        const val PACKED = """{"protected":"packed"}"""
        const val CATEGORY = "contacts"
        const val KEY = "k-1"
        const val STORED_VALUE = "stored"

        const val ACK_ID = "forward-1"
        const val MEDIATOR_ORIGIN = "https://mediator.example.org"

        val UNPACKED = unpackedOf(
            id = "m-1",
            msgType = "https://didcomm.org/basicmessage/2.0/message",
            body = "hi",
            from = PEER_DID,
            to = listOf(OWN_DID),
        )
    }
}
