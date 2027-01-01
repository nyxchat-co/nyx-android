package com.nyx.nyxchat.data.navia

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.push.BackgroundDeliveryAvailability
import com.nyx.nyxchat.data.push.BackgroundDeliverySettingRepositoryImpl
import com.nyx.nyxchat.data.push.BackgroundDeliverySwitchSignal
import com.nyx.nyxchat.data.push.DevicePushKeys
import com.nyx.nyxchat.data.push.FakeUnifiedPushGateway
import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.push.PlayServicesStatus
import com.nyx.nyxchat.data.push.PushControl
import com.nyx.nyxchat.data.push.PushRegistrar
import com.nyx.nyxchat.data.push.PushStateStore
import com.nyx.nyxchat.data.push.PushTokenClient
import com.nyx.nyxchat.data.push.PushTokens
import com.nyx.nyxchat.data.push.newPushRegistrar
import com.nyx.nyxchat.data.repository.ContactVerificationRepositoryImpl
import com.nyx.nyxchat.data.repository.MediatorRoutingRepositoryImpl
import com.nyx.nyxchat.data.repository.ReceiveDidAttributesReader
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.data.websocket.control.MediatorSession
import com.nyx.nyxchat.data.whistle.NoMailboxDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.websocket.usecase.ReadvertiseReceiveDidsUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The re-advertise pass end to end, from Room rows and the background delivery switch to the
 * advertise frames the mediator would receive (`docs/protocols/push.md`, "Advertise attributes and hints"):
 * - turning background delivery on again runs one more pass on a `push/1` connection, whose
 *   advertises carry `wake: ["message"]` again, and none on any other connection;
 * - a PENDING DIRECT row that aged out of the invite TTL gets the closing advertise from the pass,
 *   `wake: []` with no class, on a `push/1` connection only;
 * - a chat that goes ACTIVE beside that closing advertise ends up advertised as the live chat,
 *   whichever of the two is first.
 *
 * Real: the switch (over a temporary no-backup directory), the pass, the routing repository, the
 * attribute reader, the advertise writer and the control plane. Mocked: Room's DAOs, the socket and
 * Navia; the invite source is empty.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ReadvertiseClosingAndWakeTest {

    private companion object {
        const val ACTIVE_DID = "did:peer:2.Ez6LSactiveDid"
        const val AGED_OUT_DID = "did:peer:2.Ez6LSagedOutDid"
        const val PEER_DID = "did:peer:2.Ez6LSpeerDid"
        const val NONCE = "nxOV5L-Q5IU1RQVVwZqaVg"
        const val CONNECTION_ID = 5
    }

    @get:Rule
    val folder = TemporaryFolder()

    private val conversationDao: ConversationDao = mock {
        on { observeRingFacts() } doReturn kotlinx.coroutines.flow.emptyFlow()
    }
    private val groupMemberDao: GroupMemberDao = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val naviaManager: NaviaManager = mock()
    private val webSocketManager: WebSocketManager = mock()
    private val inviteRepository: InviteRepository = mock()
    private val correlator = ControlCorrelator()

    /** Every control plaintext handed to Navia, in order. */
    private val frames = mutableListOf<JSONObject>()

    private var level = PrivacyLevel.STANDARD

    private suspend fun PushRegistrar.moveTo(target: PrivacyLevel) {
        level = target
        selectTransport()
    }

    @Before
    fun setUp() = runTest {
        whenever(naviaManager.packDirectIfOpen(any(), any(), any())).thenAnswer { invocation ->
            runCatching { JSONObject(invocation.getArgument<String>(0)) }.getOrNull()?.let { frames += it }
            "packed-control"
        }
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer {
            correlator.onAck(CONNECTION_ID, listOf(frames.last().getString("id")))
            true
        }
        whenever(webSocketRepository.isConnected).thenReturn(MutableStateFlow(true))
        whenever(inviteRepository.pendingInviteDids()).thenReturn(emptyList())
        whenever(groupMemberDao.getAllOurGroupDids()).thenReturn(emptyList())
        whenever(groupMemberDao.findAllRowsByGroupDid(any())).thenReturn(emptyList())
    }

    // background delivery turned on again

    @Test
    fun `turning background delivery on again re-advertises every DID with its message wake, once`() = runTest {
        // Given an ACTIVE chat on a push-1 connection, with background delivery off
        rows(direct(ACTIVE_DID, ConversationStatus.ACTIVE))
        connected(MediatorFeature.PUSH)
        val (pass, registrar) = world()
        registrar.moveTo(PrivacyLevel.MAXIMUM)

        // When the connection's pass runs
        backgroundScope.launch { pass.readvertiseUntilCancelled() }
        runCurrent()

        // Then its advertise keeps the class and wakes nothing
        assertEquals(1, frames.size)
        assertEquals(mapOf("class" to "chat", "wake" to emptyList<String>()), attributesOf(frames.last()))

        // When the user turns background delivery on again
        registrar.moveTo(PrivacyLevel.STANDARD)
        runCurrent()

        // Then one more pass gives the DID its message wake back on this connection
        assertEquals(2, frames.size)
        assertEquals(ACTIVE_DID, frames.last().getString("from"))
        assertEquals(mapOf("class" to "chat", "wake" to listOf("message")), attributesOf(frames.last()))

        // And a switch that is already on starts nothing
        registrar.moveTo(PrivacyLevel.STANDARD)
        runCurrent()
        assertEquals(2, frames.size)
    }

    @Test
    fun `without push-1, turning background delivery on again sends nothing`() = runTest {
        // Given an ACTIVE chat on a connection whose session lists no feature, background delivery off
        rows(direct(ACTIVE_DID, ConversationStatus.ACTIVE))
        connected()
        val (pass, registrar) = world()
        registrar.moveTo(PrivacyLevel.MAXIMUM)
        backgroundScope.launch { pass.readvertiseUntilCancelled() }
        runCurrent()

        // When
        registrar.moveTo(PrivacyLevel.STANDARD)
        runCurrent()

        // Then the connection's own pass sent the binding alone, and nothing else went out
        assertEquals(listOf(setOf("session")), frames.map { it.getJSONObject("body").keys().asSequence().toSet() })
    }

    // aged-out PENDING DIRECT rows

    @Test
    fun `an aged-out PENDING DIRECT DID gets its closing advertise from the pass`() = runTest {
        // Given an ACTIVE chat and a scanner-side row past the invite TTL, on a push-1 connection
        val agedOutAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        rows(direct(ACTIVE_DID, ConversationStatus.ACTIVE), direct(AGED_OUT_DID, ConversationStatus.PENDING, createdAt = agedOutAt))
        connected(MediatorFeature.PUSH)
        val (pass, _) = world()

        // When
        pass()

        // Then the live chat keeps its wake, and the aged-out DID gets wake [] with no class
        val byDid = frames.associateBy { it.getString("from") }
        assertEquals(setOf(ACTIVE_DID, AGED_OUT_DID), byDid.keys)
        assertEquals(2, frames.size)
        assertEquals(mapOf("class" to "chat", "wake" to listOf("message")), attributesOf(byDid.getValue(ACTIVE_DID)))
        assertEquals(mapOf("wake" to emptyList<String>()), attributesOf(byDid.getValue(AGED_OUT_DID)))
    }

    @Test
    fun `without push-1 the pass leaves an aged-out PENDING DIRECT DID alone`() = runTest {
        // Given the same rows on a connection whose session lists no feature
        val agedOutAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L
        rows(direct(ACTIVE_DID, ConversationStatus.ACTIVE), direct(AGED_OUT_DID, ConversationStatus.PENDING, createdAt = agedOutAt))
        connected()
        val (pass, _) = world()

        // When
        val summary = pass()

        // Then the pass is one advertise, of the live chat, and it is the binding alone
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 1, failed = 0, skipped = 0), summary)
        assertEquals(listOf(setOf("session")), frames.map { it.getJSONObject("body").keys().asSequence().toSet() })
    }

    // a waiting scan that goes live beside its closing advertise

    @Test
    fun `an accept that lands while the closing advertise is in flight is followed by the live one`() = runTest {
        connected(MediatorFeature.PUSH)
        val world = world()
        val scan = agedOutScan()
        // Given the closing advertise on the wire, not answered yet
        val unanswered = mutableListOf<String>()
        whenever(webSocketManager.sendOnConnection(any(), any())).thenAnswer { unanswered.add(frames.last().getString("id")) }
        backgroundScope.launch { world.pass() }
        runCurrent()
        assertEquals(listOf(mapOf("wake" to emptyList<String>())), frames.map(::attributesOf))

        // When the accept lands
        assertTrue(world.contacts().activateScan(scan, shown = false, pair = null))
        runCurrent()

        // Then the live advertise waits for the answer and is the last one of the DID
        assertEquals(1, frames.size)
        correlator.onAck(CONNECTION_ID, unanswered.toList())
        runCurrent()
        assertEquals(listOf(AGED_OUT_DID, AGED_OUT_DID), frames.map { it.getString("from") })
        assertEquals(mapOf("class" to "chat", "wake" to listOf("message")), attributesOf(frames.last()))
    }

    @Test
    fun `an accept that lands before the closing advertise is written leaves nothing to close`() = runTest {
        connected(MediatorFeature.PUSH)
        val world = world()
        val scan = agedOutScan()
        // Given a pass that has listed the DID as aged out, with the accept landing right after
        whenever(webSocketRepository.isConnected).thenAnswer {
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { world.contacts().activateScan(scan, shown = false, pair = null) }
            MutableStateFlow(true)
        }

        // When
        world.pass()
        runCurrent()

        // Then every advertise of the DID is the live one
        assertEquals(List(2) { mapOf("class" to "chat", "wake" to listOf("message")) }, frames.map(::attributesOf))
        assertEquals(setOf(AGED_OUT_DID), frames.map { it.getString("from") }.toSet())
    }

    /** A scan past the invite TTL as the only row, which [ConversationDao.activateScan] turns ACTIVE; returns its id. */
    private suspend fun agedOutScan(): String {
        var row = direct(AGED_OUT_DID, ConversationStatus.PENDING, createdAt = System.currentTimeMillis() - AppConstants.Invite.PENDING_REQUEST_TTL_MS - 60_000L)
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenAnswer { listOf(row) }
        whenever(conversationDao.findAnyConversationCandidates(AGED_OUT_DID)).thenAnswer { listOf(row) }
        whenever(conversationDao.getConversationById(row.id)).thenAnswer { row }
        whenever(conversationDao.activateScan(any(), any(), any(), any(), anyOrNull())).thenAnswer {
            if (row.status == ConversationStatus.ACTIVE.name) return@thenAnswer 0
            row = row.copy(status = ConversationStatus.ACTIVE.name)
            1
        }
        return row.id
    }

    private data class World(val pass: ReadvertiseReceiveDidsUseCase, val registrar: PushRegistrar, val advertiser: MediatorAuthAdvertiser)

    private fun World.contacts() = ContactVerificationRepositoryImpl(conversationDao, mock(), mock(), mock(), mock(), advertiser, naviaManager, mock(), { inviteRepository })

    /**
     * The pass over the real chain, with the switch it reads and listens to, and the registrar that
     * moves the switch. The registrar's mediator lists no push, so it sends no push frame of its own.
     */
    private fun TestScope.world(): World {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val keystore = JcaPushKeystore()
        val store = PushStateStore(keystore) { File(folder.root, "no_backup") }
        val signal = BackgroundDeliverySwitchSignal()
        val availability = BackgroundDeliveryAvailability(true) { PlayServicesStatus.READY }
        val switch = BackgroundDeliverySettingRepositoryImpl(
            availability = availability,
            gateway = FakeUnifiedPushGateway(),
            store = store,
            signal = signal,
            ioDispatcher = dispatcher,
        )
        val registrar = newPushRegistrar(
            control = object : PushControl {
                override fun listsPush() = false

                override fun listsUnifiedPush() = false

                override fun listsCall() = false

                override fun vapidKey(): String? = null

                override suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean): ControlResult = ControlResult.Acked
            },
            store = store,
            keys = DevicePushKeys(keystore),
            tokens = PushTokens(
                object : PushTokenClient {
                    override suspend fun deleteToken() = Unit

                    override suspend fun fetchToken() = "token"

                    override suspend fun deleteInstallation() = Unit
                },
                store,
                dispatcher,
            ) { File(folder.root, "no_backup") },
            availability = availability,
            wakeNotifier = object : WakeNotifier {
                override fun notifyWake(kinds: Set<NotificationKind>) = Unit

                override fun canShowMessageWakes() = true

                override fun canShowRing() = true
            },
            switchSignal = signal,
            ioDispatcher = dispatcher,
            scope = CoroutineScope(dispatcher),
            today = { 0L },
            level = { level },
        )
        val advertiser = MediatorAuthAdvertiser(
            controlClient = MediatorControlClient(
                correlator = correlator,
                webSocketManager = dagger.Lazy { webSocketManager },
                naviaManager = naviaManager,
                mediatorDidRepository = mock<MediatorDidRepository>(),
                lockDeadlineCheck = { false },
            ),
            attributes = dagger.Lazy { ReceiveDidAttributesReader(conversationDao, groupMemberDao) },
            backgroundDelivery = switch,
            navia = mock(),
            mailboxDids = NoMailboxDids,
            mailboxLinks = dagger.Lazy { mock() },
            scope = backgroundScope,
        )
        val pass = ReadvertiseReceiveDidsUseCase(
            inviteRepository = inviteRepository,
            mediatorRoutingRepository = MediatorRoutingRepositoryImpl(conversationDao, groupMemberDao, advertiser, mock()),
            webSocketRepository = webSocketRepository,
            backgroundDeliverySetting = switch,
            mailboxDids = NoMailboxDids,
            settleMainSocket = { mock() },
        )
        return World(pass, registrar, advertiser)
    }

    private fun connected(vararg features: MediatorFeature) {
        correlator.onAuthenticated(CONNECTION_ID, MediatorSession(nonce = NONCE, features = features.toSet()))
    }

    /** The DIRECT rows Room holds, each found by our DID on it. */
    private suspend fun rows(vararg entities: ConversationEntity) {
        whenever(conversationDao.getConversationsByType(ConversationType.DIRECT.name)).thenReturn(entities.toList())
        for (entity in entities) {
            val ourDid = ConversationMapper.toDomainModel(entity).participants.first { it.isCurrentUser }.userId
            whenever(conversationDao.findAnyConversationCandidates(ourDid)).thenReturn(listOf(entity))
        }
    }

    private fun direct(ourDid: String, status: ConversationStatus, createdAt: Long = System.currentTimeMillis()) = ConversationMapper.toEntity(
        Conversation(
            id = "direct-$ourDid",
            name = null,
            participants = listOf(
                Participant(PEER_DID, "Sara", null, ParticipantRole.MEMBER, createdAt, isCurrentUser = false),
                Participant(ourDid, "Me", null, ParticipantRole.MEMBER, createdAt, isCurrentUser = true),
            ),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = createdAt,
            updatedAt = createdAt,
            type = ConversationType.DIRECT,
            status = status,
            avatarUrl = null,
        ),
    )

    /** An advertise's body without its `session`, with `wake` as a list. */
    private fun attributesOf(frame: JSONObject): Map<String, Any?> {
        val body = frame.getJSONObject("body")
        assertEquals(NONCE, body.getString("session"))
        return body.keys().asSequence().filter { it != "session" }.associateWith { key ->
            when (val value = body.get(key)) {
                is JSONArray -> (0 until value.length()).map { value.get(it) }
                else -> value
            }
        }
    }
}
