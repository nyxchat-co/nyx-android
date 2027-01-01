package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.CallTokenKat
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.websocket.model.AdvertiseAttrs
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.websocket.model.WakeType
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tests for the advertise writer's attributes (`docs/protocols/push.md`, "Advertise attributes and hints";
 * `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"): what goes out with no feature listed (today's frame, byte for byte),
 * the control frame an advertise with attributes becomes on a `push/1` connection, the background
 * delivery switch, NACKs, and the one serialised writer per DID.
 *
 * The control plane is real ([ControlCorrelator], [MediatorControlClient]) over a mocked socket and
 * Navia, so the plaintext checked is the one the mediator would receive. The attributes come from a
 * mocked [ReceiveDidAttributesReader]; its own rules are `ReceiveDidAttributesReaderTest`'s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MediatorAuthAdvertiserAttributesTest {

    private companion object {
        const val DID = "did:peer:2.Ez6LSadvertisedDid"
        const val OTHER_DID = "did:peer:2.Ez6LSotherDid"
        const val OWN_DID = "did:peer:2.Ez6LSourDeviceDid"
        const val MAILBOX_ROOT = "did:peer:2.Ez6LSmailboxRoot"
        const val MAILBOX_DID = "did:peer:2.Ez6LSourMailboxDid"
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val CONNECTION_ID = 7
        const val AUTH_TYPE = "https://didcomm.org/navia/1.0/auth"
        const val CONTROL_PACKED = "packed-control-auth"
    }

    private val naviaManager: NaviaManager = mock()
    private val navia: NaviaManager = mock()
    private val webSocketManager: WebSocketManager = mock()
    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val reader: ReceiveDidAttributesReader = mock()
    private val setting: BackgroundDeliverySettingRepository = mock()
    private val correlator = ControlCorrelator()

    private val controlClient = MediatorControlClient(
        correlator = correlator,
        webSocketManager = dagger.Lazy { webSocketManager },
        naviaManager = naviaManager,
        mediatorDidRepository = mediatorDidRepository,
        lockDeadlineCheck = { false },
    )

    /** The control plaintexts handed to Navia, in order. */
    private val controlFrames = mutableListOf<JSONObject>()

    /** How the mediator answers each control frame as it is written; null leaves it unanswered. */
    private var answer: ((JSONObject) -> Unit)? = { frame -> correlator.onAck(CONNECTION_ID, listOf(frame.getString("id"))) }

    private fun TestScope.advertiser() = MediatorAuthAdvertiser(
        controlClient = controlClient,
        attributes = dagger.Lazy { reader },
        backgroundDelivery = setting,
        navia = navia,
        mailboxDids = NoMailboxDids,
        mailboxLinks = dagger.Lazy { mock() },
        scope = backgroundScope,
    )

    @Before
    fun setUp() = runTest {
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
            runCatching { JSONObject(invocation.getArgument<String>(0)) }.getOrNull()?.let { controlFrames += it }
            CONTROL_PACKED
        }
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer {
            answer?.invoke(controlFrames.last())
            true
        }
        whenever(setting.isOn()).thenReturn(true)
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.of(DidClass.CHAT))
    }

    private fun connected(vararg features: MediatorFeature, id: Int = CONNECTION_ID) {
        correlator.onAuthenticated(id, MediatorSession(nonce = NONCE, features = features.toSet()))
    }

    private fun bodyOf(frame: JSONObject): Map<String, Any?> {
        val body = frame.getJSONObject("body")
        return body.keys().asSequence().associateWith { key ->
            when (val value = body.get(key)) {
                is JSONArray -> (0 until value.length()).map { value.get(it) }
                else -> value
            }
        }
    }

    @Test
    fun `the advertise of a callable chat DID is the mediator's advertise-call-auth`() = runTest {
        val fixture = JSONObject(checkNotNull(javaClass.getResourceAsStream("/calls/advertise-call-auth.json")).use { String(it.readBytes(), Charsets.UTF_8) })
        val expected = fixture.getJSONObject("body")
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        val attrs = AdvertiseAttrs(DidClass.CHAT, setOf(WakeType.MESSAGE, WakeType.RING), call = true, callAuth = expected.getString("call_auth"))
        whenever(reader.attributesFor(DID, AdvertiseRequest.Changed)).thenReturn(attrs)

        advertiser().advertise(DID, AdvertiseRequest.Changed)

        val frame = controlFrames.single()
        assertEquals(fixture.getString("type"), frame.getString("type"))
        assertEquals(bodyOf(JSONObject().put("body", expected.put("session", NONCE))), bodyOf(frame))
    }

    // no feature: the binding alone

    @Test
    fun `with no feature listed, every advertise is a live frame with the session and nothing else`() = runTest {
        val requests = listOf(AdvertiseRequest.Opening(DidClass.CHAT)) +
            ReceiveDidSource.entries.map { AdvertiseRequest.Listed(it) }
        for (features in listOf(emptyArray(), arrayOf(MediatorFeature.ICE_SERVERS, MediatorFeature.BLOB))) {
            connected(*features)
            for (request in requests) {
                val before = controlFrames.size

                assertEquals(Result.Success(Unit), advertiser().advertise(DID, request))

                assertEquals(before + 1, controlFrames.size)
                val frame = controlFrames.last()
                assertEquals(AUTH_TYPE, frame.getString("type"))
                assertEquals(DID, frame.getString("from"))
                assertEquals(BuildConfig.FIXED_MEDIATOR_DID, frame.getJSONArray("to").getString(0))
                // The nonce binds it to this connection; no attribute rides on it
                assertEquals(mapOf("session" to NONCE), bodyOf(frame))
            }
        }
        verifyNoInteractions(reader)
    }

    @Test
    fun `with no session at all, an advertise is refused before anything is packed`() = runTest {
        correlator.onAuthenticated(CONNECTION_ID, session = null)

        assertTrue(advertiser().advertise(DID, AdvertiseRequest.Opening(DidClass.CONNECTION)) is Result.Error)

        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `with no feature listed, a change sends nothing`() = runTest {
        connected()

        assertEquals(Result.Success(Unit), advertiser().advertise(DID, AdvertiseRequest.Changed))

        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
        verifyNoInteractions(reader)
    }

    // push/1: a control frame

    @Test
    fun `on a push connection an advertise is a control frame from the advertised DID with session, class and wake`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(reader.attributesFor(DID, AdvertiseRequest.Opening(DidClass.CONNECTION))).thenReturn(AdvertiseAttrs.of(DidClass.CONNECTION))

        val result = advertiser().advertise(DID, AdvertiseRequest.Opening(DidClass.CONNECTION))

        assertEquals(Result.Success(Unit), result)
        verify(naviaManager).packDirectIfOpen(any(), eq(DID), eq(BuildConfig.FIXED_MEDIATOR_DID))
        verify(webSocketManager).sendOnConnection(eq(CONNECTION_ID), eq(CONTROL_PACKED))
        val frame = controlFrames.single()
        assertEquals(AUTH_TYPE, frame.getString("type"))
        assertEquals(DID, frame.getString("from"))
        assertEquals(mapOf("session" to NONCE, "class" to "connection", "wake" to listOf("message")), bodyOf(frame))
    }

    @Test
    fun `an advertise reads its attributes when it is written, for the request it was given`() = runTest {
        connected(MediatorFeature.PUSH)

        advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.INVITE))

        verify(reader).attributesFor(DID, AdvertiseRequest.Listed(ReceiveDidSource.INVITE))
    }

    @Test
    fun `a muted DID is advertised with its class and an empty wake`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.of(DidClass.CHAT, muted = true))

        advertiser().advertise(DID, AdvertiseRequest.Changed)

        assertEquals(mapOf("session" to NONCE, "class" to "chat", "wake" to emptyList<Any>()), bodyOf(controlFrames.single()))
    }

    @Test
    fun `the closing advertise carries an empty wake and no class`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.CLOSING)

        advertiser().advertise(DID, AdvertiseRequest.Changed)

        assertEquals(mapOf("session" to NONCE, "wake" to emptyList<Any>()), bodyOf(controlFrames.single()))
    }

    @Test
    fun `the closing advertise says call false when the session lists call, so a blocked or deleted DID is no longer callable`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.CLOSING)

        advertiser().advertise(DID, AdvertiseRequest.Changed)

        assertEquals(mapOf("session" to NONCE, "wake" to emptyList<Any>(), "call" to false), bodyOf(controlFrames.single()))
    }

    @Test
    fun `a callable DID sends no call key, no verifier and no ring when the session lists no call, over Tor or not`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(reader.attributesFor(any(), any())).thenReturn(callable())

        advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        val body = bodyOf(controlFrames.single())
        assertFalse(body.containsKey("call"))
        assertFalse(body.containsKey("call_auth"))
        assertEquals(emptyList<Any>(), (body["wake"] as List<*>).filter { it == "ring" })
    }

    @Test
    fun `a callable DID says call true with the verifier of its ring token and the ring wake, and never its peer's DID`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        val ring = CallTokenKat.aliceRingsBob
        whenever(reader.attributesFor(any(), any())).thenReturn(callable())
        whenever(navia.callVerifierIfOpen(DID, "did:peer:2.Ez6LSpeer")).thenReturn(ring.verifier)

        advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        assertEquals(
            mapOf("session" to NONCE, "class" to "chat", "wake" to listOf("message", "ring"), "call" to true, "call_auth" to ring.verifierB64Url),
            bodyOf(controlFrames.single()),
        )
        assertFalse(controlFrames.single().toString().contains("did:peer:2.Ez6LSpeer"))
    }

    @Test
    fun `a group DID says call true with the verifier its ring key gives`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs(DidClass.CHAT, setOf(WakeType.MESSAGE, WakeType.RING), call = true, callAuth = "verifier"))

        advertiser().advertise(DID, AdvertiseRequest.Changed)

        assertEquals(mapOf("session" to NONCE, "class" to "chat", "wake" to listOf("message", "ring"), "call" to true, "call_auth" to "verifier"), bodyOf(controlFrames.single()))
    }

    @Test
    fun `a callable DID whose verifier cannot be derived says call false and asks for no ring wake`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        whenever(reader.attributesFor(any(), any())).thenReturn(callable())
        whenever(navia.callVerifierIfOpen(any(), any())).thenThrow(IllegalStateException("no key"))

        advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        assertEquals(
            mapOf("session" to NONCE, "class" to "chat", "wake" to listOf("message"), "call" to false),
            bodyOf(controlFrames.single()),
        )
    }

    @Test
    fun `a callable DID is not advertised while Navia is closed, so no call false reaches the mediator`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        whenever(reader.attributesFor(any(), any())).thenReturn(callable())
        whenever(navia.callVerifierIfOpen(any(), any())).thenThrow(NaviaClosedException())

        val result = advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        assertTrue(result is Result.Error)
        assertEquals(emptyList<JSONObject>(), controlFrames)
    }

    @Test
    fun `a change of a mailbox did writes nothing on the main socket and asks its own link for the call verifier`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        val links: MailboxLinks = mock()
        val mailboxDids = object : MailboxDids by NoMailboxDids {
            override suspend fun isMailbox(did: String): Boolean = did == DID
        }
        val advertiser = MediatorAuthAdvertiser(controlClient, navia, dagger.Lazy { reader }, setting, mailboxDids, dagger.Lazy { links }, backgroundScope)

        assertEquals(Result.Success(Unit), advertiser.advertise(DID, AdvertiseRequest.Changed))
        assertEquals(Result.Success(Unit), advertiser.advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)))

        verify(links, times(1)).syncCallAuth(DID)
        assertEquals(emptyList<JSONObject>(), controlFrames)
    }

    @Test
    fun `a chat a linked device names by its root is advertised from the DID it speaks as, by every way of advertising`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL)
        val links: MailboxLinks = mock()
        val own = object : DeviceReceiveDids by DeviceReceiveDids.None {
            override suspend fun speakingAs(dids: List<String>): List<String> = dids.mapNotNull { mapOf(DID to OWN_DID, MAILBOX_ROOT to MAILBOX_DID)[it] }
        }
        val mailboxDids = object : MailboxDids by NoMailboxDids {
            override suspend fun isMailbox(did: String): Boolean = did == MAILBOX_DID
        }
        val advertiser = MediatorAuthAdvertiser(controlClient, navia, dagger.Lazy { reader }, setting, mailboxDids, dagger.Lazy { links }, backgroundScope, dagger.Lazy { own })

        advertiser.advertise(DID, AdvertiseRequest.Changed)
        advertiser.advertiseClosing(DID)
        advertiser.advertiseLater(DID)
        runCurrent()
        // A DID that names no root here stays itself, and a root whose own DID is a mailbox goes to that mailbox's link
        advertiser.advertise(OTHER_DID, AdvertiseRequest.Changed)
        advertiser.advertise(MAILBOX_ROOT, AdvertiseRequest.Changed)

        assertEquals(listOf(OWN_DID, OWN_DID, OWN_DID, OTHER_DID), controlFrames.map { it.getString("from") })
        verify(reader, times(3)).attributesFor(OWN_DID, AdvertiseRequest.Changed)
        verify(links).syncCallAuth(MAILBOX_DID)
    }

    private fun callable() = AdvertiseAttrs.of(DidClass.CHAT).copy(
        call = true,
        callPeer = "did:peer:2.Ez6LSpeer",
        wake = AdvertiseAttrs.of(DidClass.CHAT).wake + com.nyx.nyxchat.domain.websocket.model.WakeType.RING,
    )

    @Test
    fun `with background delivery off every wake is empty and the class stays`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(setting.isOn()).thenReturn(false)
        for (didClass in DidClass.entries) {
            whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.of(didClass))

            advertiser().advertise(DID, AdvertiseRequest.Opening(didClass))

            assertEquals(mapOf("session" to NONCE, "class" to didClass.wire, "wake" to emptyList<Any>()), bodyOf(controlFrames.last()))
        }
    }

    @Test
    fun `with call listed beside push an advertise still carries no call, call_auth or ring`() = runTest {
        connected(MediatorFeature.PUSH, MediatorFeature.CALL, MediatorFeature.ICE_SERVERS)

        advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        val frame = controlFrames.single()
        assertEquals(setOf("session", "class", "wake"), bodyOf(frame).keys)
        assertFalse(frame.toString().contains("ring"))
    }

    @Test
    fun `a DID with nothing left to say is not advertised`() = runTest {
        connected(MediatorFeature.PUSH)
        whenever(reader.attributesFor(any(), any())).thenReturn(null)

        assertEquals(Result.Success(Unit), advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)))

        verify(naviaManager, never()).packDirectIfOpen(any(), any(), any())
    }

    @Test
    fun `an advertise with attributes waits the 30 s AUTH budget for its answer`() = runTest {
        connected(MediatorFeature.PUSH)
        answer = null

        val pending = async { advertiser().advertise(DID, AdvertiseRequest.Changed) }
        advanceTimeBy(AppConstants.Mediator.AUTH_ACK_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(pending.isCompleted)

        advanceTimeBy(2)
        runCurrent()
        assertTrue(pending.await() is Result.Error)
    }

    // NACKs

    @Test
    fun `a NACKed advertise is an error and is not sent again by the writer`() = runTest {
        connected(MediatorFeature.PUSH)
        answer = { frame -> correlator.onNack(CONNECTION_ID, listOf(frame.getString("id")), NackCode.INVALID, null) }

        val result = advertiser().advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))

        assertTrue(result is Result.Error)
        assertEquals(1, controlFrames.size)
    }

    @Test
    fun `after rate_limited the pass and changes wait for a later connection, and a new DID still goes out`() = runTest {
        connected(MediatorFeature.PUSH)
        val advertiser = advertiser()
        answer = { frame -> correlator.onNack(CONNECTION_ID, listOf(frame.getString("id")), NackCode.RATE_LIMITED, 600) }
        assertTrue(advertiser.advertise(DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)) is Result.Error)
        answer = { frame -> correlator.onAck(CONNECTION_ID, listOf(frame.getString("id"))) }

        // When, on the same connection
        val listed = advertiser.advertise(OTHER_DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION))
        val changed = advertiser.advertise(OTHER_DID, AdvertiseRequest.Changed)
        val opening = advertiser.advertise(OTHER_DID, AdvertiseRequest.Opening(DidClass.CONNECTION))

        // Then only the new DID, which needs its binding now, was written
        assertTrue(listed is Result.Error)
        assertTrue(changed is Result.Error)
        assertEquals(Result.Success(Unit), opening)
        assertEquals(2, controlFrames.size)

        // ...and the next connection advertises again
        connected(MediatorFeature.PUSH, id = CONNECTION_ID + 1)
        answer = { frame -> correlator.onAck(CONNECTION_ID + 1, listOf(frame.getString("id"))) }
        assertEquals(Result.Success(Unit), advertiser.advertise(OTHER_DID, AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION)))
        assertEquals(3, controlFrames.size)
    }

    @Test
    fun `unavailable with retry_after_s waits for a later connection, unavailable without it does not`() = runTest {
        connected(MediatorFeature.PUSH)
        val advertiser = advertiser()
        answer = { frame -> correlator.onNack(CONNECTION_ID, listOf(frame.getString("id")), NackCode.UNAVAILABLE, null) }
        advertiser.advertise(DID, AdvertiseRequest.Changed)
        answer = { frame -> correlator.onAck(CONNECTION_ID, listOf(frame.getString("id"))) }
        assertEquals(Result.Success(Unit), advertiser.advertise(DID, AdvertiseRequest.Changed))

        answer = { frame -> correlator.onNack(CONNECTION_ID, listOf(frame.getString("id")), NackCode.UNAVAILABLE, 30) }
        advertiser.advertise(DID, AdvertiseRequest.Changed)
        answer = { frame -> correlator.onAck(CONNECTION_ID, listOf(frame.getString("id"))) }
        assertTrue(advertiser.advertise(DID, AdvertiseRequest.Changed) is Result.Error)
        assertEquals(3, controlFrames.size)
    }

    // one writer per DID

    @Test
    fun `two changes of one DID go out one after the other, the later reading the newer state`() = runTest {
        connected(MediatorFeature.PUSH)
        answer = null
        val advertiser = advertiser()
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.of(DidClass.CHAT))

        // Given a first advertise written and waiting for its ACK
        val first = async { advertiser.advertise(DID, AdvertiseRequest.Changed) }
        runCurrent()
        assertEquals(1, controlFrames.size)

        // When the conversation is muted and its change asks for an advertise
        whenever(reader.attributesFor(any(), any())).thenReturn(AdvertiseAttrs.of(DidClass.CHAT, muted = true))
        val second = async { advertiser.advertise(DID, AdvertiseRequest.Changed) }
        runCurrent()

        // Then the second waits for the first, and reads the state only once its turn comes
        assertEquals(1, controlFrames.size)
        verify(reader, org.mockito.kotlin.times(1)).attributesFor(any(), any())

        correlator.onAck(CONNECTION_ID, listOf(controlFrames[0].getString("id")))
        runCurrent()
        assertEquals(Result.Success(Unit), first.await())
        assertEquals(2, controlFrames.size)
        assertEquals(emptyList<Any>(), bodyOf(controlFrames[1])["wake"])

        correlator.onAck(CONNECTION_ID, listOf(controlFrames[1].getString("id")))
        assertEquals(Result.Success(Unit), second.await())
    }

    @Test
    fun `advertises of different DIDs do not wait for each other`() = runTest {
        connected(MediatorFeature.PUSH)
        answer = null
        val advertiser = advertiser()

        val first = async { advertiser.advertise(DID, AdvertiseRequest.Changed) }
        val second = async { advertiser.advertise(OTHER_DID, AdvertiseRequest.Changed) }
        runCurrent()

        assertEquals(listOf(DID, OTHER_DID), controlFrames.map { it.getString("from") })
        controlFrames.forEach { correlator.onAck(CONNECTION_ID, listOf(it.getString("id"))) }
        assertEquals(Result.Success(Unit), first.await())
        assertEquals(Result.Success(Unit), second.await())
    }

    @Test
    fun `a change asked for in the background returns at once and is advertised on the writer's scope`() = runTest {
        connected(MediatorFeature.PUSH)
        val advertiser = advertiser()

        advertiser.advertiseLater(DID)
        assertTrue(controlFrames.isEmpty())
        runCurrent()

        verify(reader).attributesFor(DID, AdvertiseRequest.Changed)
        assertEquals(DID, controlFrames.single().getString("from"))
    }
}
