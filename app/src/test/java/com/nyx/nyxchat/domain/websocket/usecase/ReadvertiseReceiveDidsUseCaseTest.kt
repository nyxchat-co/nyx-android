package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.repository.MediatorRoutingRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.ReceiveDidSource
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [ReadvertiseReceiveDidsUseCase].
 *
 * The advertiser is a recording fake rather than a mock: the properties worth pinning are about
 * timing (how many advertises are in flight, which ones start after the connection drops or the
 * pass is cancelled), and a fake whose advertises park on per-DID gates makes each of those a
 * plain assertion under the test dispatcher.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadvertiseReceiveDidsUseCaseTest {

    private val inviteRepository: InviteRepository = mock()
    private val webSocketRepository: WebSocketRepository = mock()
    private val setting: BackgroundDeliverySettingRepository = mock()
    private val routing = RecordingRoutingRepository()

    private class HeldMailboxes(var held: Set<String> = emptySet(), var movingBack: List<String> = emptyList()) : MailboxDids {
        override suspend fun movingBack(): List<String> = movingBack
        override suspend fun isMailbox(did: String): Boolean = did in held
        override suspend fun withoutMailboxes(dids: List<String>): List<String> = dids.filter { it !in held }
        override suspend fun hasAny(): Boolean = held.isNotEmpty()
    }

    private val mailboxDids = HeldMailboxes()
    private val settler: MainSocketSettler = mock()
    private val connected = MutableStateFlow(true)

    /** The switch's off-to-on signal, as the setting repository emits it. */
    private val turnedOn = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val useCase = ReadvertiseReceiveDidsUseCase(
        inviteRepository = inviteRepository,
        mediatorRoutingRepository = routing,
        webSocketRepository = webSocketRepository,
        backgroundDeliverySetting = setting,
        mailboxDids = mailboxDids,
        settleMainSocket = { settler },
    )

    @Before
    fun setUp() = runTest {
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        whenever(setting.turnedOn).thenReturn(turnedOn)
        whenever(inviteRepository.pendingInviteDids()).thenReturn(emptyList())
        whenever(inviteRepository.dropUnansweredInvites(any(), any())).thenReturn(emptyList())
    }

    // what gets advertised

    @Test
    fun `should advertise every DID the device receives on`() = runTest {
        // Given one DID from each source
        givenSources(invite = listOf(WHISTLE_1, INVITE_1), conversation = listOf(DIRECT_1, GROUP_1))

        // When
        val summary = useCase()

        // Then
        assertEquals(setOf(WHISTLE_1, INVITE_1, DIRECT_1, GROUP_1), routing.started.toSet())
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 4, failed = 0, skipped = 0), summary)
    }

    private fun withDevices(links: List<String>, speakingAs: Map<String, String> = emptyMap()) = ReadvertiseReceiveDidsUseCase(
        inviteRepository = inviteRepository,
        mediatorRoutingRepository = routing,
        webSocketRepository = webSocketRepository,
        backgroundDeliverySetting = setting,
        mailboxDids = mailboxDids,
        settleMainSocket = { settler },
        deviceDids = object : DeviceReceiveDids {
            override suspend fun linkDids() = links

            override suspend fun speakingAs(dids: List<String>) = dids.map { speakingAs[it] ?: it }
        },
    )

    @Test
    fun `the link DIDs of this install are advertised as link DIDs, with no wake, and no source claims them`() = runTest {
        givenSources(conversation = listOf(DIRECT_1))

        val summary = withDevices(links = listOf("did:peer:link-1", "did:peer:link-2"))()

        assertEquals(AdvertiseRequest.Link, routing.requests["did:peer:link-1"])
        assertEquals(AdvertiseRequest.Link, routing.requests["did:peer:link-2"])
        assertEquals(AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION), routing.requests[DIRECT_1])
        assertEquals(3, summary.total)
    }

    @Test
    fun `a linked device advertises its own DID where the chat names the root`() = runTest {
        givenSources(conversation = listOf(DIRECT_1, GROUP_1))

        withDevices(links = emptyList(), speakingAs = mapOf(DIRECT_1 to "did:peer:device-of-direct"))()

        assertEquals(listOf("did:peer:device-of-direct", GROUP_1), routing.started)
    }

    @Test
    fun `a mailbox DID in any source is left out of the pass`() = runTest {
        mailboxDids.held = setOf(INVITE_1, DIRECT_1)
        givenSources(invite = listOf(WHISTLE_1, INVITE_1), conversation = listOf(DIRECT_1, GROUP_1))

        val summary = useCase()

        assertEquals(listOf(WHISTLE_1, GROUP_1), routing.started)
        assertEquals(2, summary.total)
    }

    @Test
    fun `the new did of an unanswered move back is advertised as a conversation did`() = runTest {
        mailboxDids.movingBack = listOf("did:peer:2.moving-back")
        givenSources(conversation = listOf(DIRECT_1))

        useCase()

        assertEquals(listOf(DIRECT_1, "did:peer:2.moving-back"), routing.started)
    }

    @Test
    fun `should advertise pending invite DIDs first, then conversation DIDs`() = runTest {
        // Given more DIDs than may be in flight at once, so the order survives the cap
        givenSources(
            invite = listOf(WHISTLE_1, WHISTLE_2, INVITE_1),
            conversation = listOf(DIRECT_1, GROUP_1),
        )

        // When
        useCase()

        // Then the costliest route to lose comes back first
        assertEquals(listOf(WHISTLE_1, WHISTLE_2, INVITE_1, DIRECT_1, GROUP_1), routing.started)
    }

    @Test
    fun `should advertise a DID that appears in two sources once`() = runTest {
        // Given an offered invite whose DID already sits on a direct conversation
        givenSources(invite = listOf(INVITE_1), conversation = listOf(INVITE_1, DIRECT_1))

        // When
        val summary = useCase()

        // Then it keeps its first position and costs one AUTH
        assertEquals(listOf(INVITE_1, DIRECT_1), routing.started)
        assertEquals(2, summary.total)
    }

    @Test
    fun `should advertise each DID as the source that listed it`() = runTest {
        // Given one DID from each source
        givenSources(invite = listOf(WHISTLE_1, INVITE_1), conversation = listOf(DIRECT_1, GROUP_1))

        // When
        useCase()

        // Then the writer reads each one's attributes from its own source when it writes it
        assertEquals(
            mapOf(
                WHISTLE_1 to AdvertiseRequest.Listed(ReceiveDidSource.INVITE),
                INVITE_1 to AdvertiseRequest.Listed(ReceiveDidSource.INVITE),
                DIRECT_1 to AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION),
                GROUP_1 to AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION),
            ),
            routing.requests,
        )
    }

    @Test
    fun `a DID that an invite and a conversation both list is advertised once, as the invite`() = runTest {
        // Given one DID in both sources
        givenSources(invite = listOf(INVITE_1), conversation = listOf(INVITE_1, DIRECT_1))

        // When
        useCase()

        // Then the invite entry wins (docs/protocols/push.md, "Advertise attributes and hints")
        assertEquals(listOf(INVITE_1, DIRECT_1), routing.started)
        assertEquals(AdvertiseRequest.Listed(ReceiveDidSource.INVITE), routing.requests[INVITE_1])
    }

    @Test
    fun `should advertise nothing when the device receives on no DIDs`() = runTest {
        // When
        val summary = useCase()

        // Then
        assertTrue(routing.started.isEmpty())
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 0, failed = 0, skipped = 0), summary)
    }

    // closing advertises (push/1 only)

    @Test
    fun `without push-1 the pass sweeps no invite and closes no aged-out DID`() = runTest {
        // Given a connection whose advertises carry no attributes, and an aged-out PENDING DIRECT DID
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1))
        routing.agedOutDids = listOf(AGED_OUT_1)

        // When
        val summary = useCase()

        // Then the pass is today's: the three sources and nothing else
        assertEquals(listOf(WHISTLE_1, DIRECT_1), routing.started)
        assertEquals(2, summary.total)
        assertEquals(0, routing.agedOutReads)
        verify(inviteRepository, never()).sweepExpiredInvites()
    }

    @Test
    fun `with push-1 the pass sweeps expired invites before it reads the pending ones`() = runTest {
        // Given
        routing.attributes = true
        givenSources(invite = listOf(INVITE_1))

        // When
        useCase()

        // Then an invite past its TTL gets its closing advertise from the sweep, on this connection
        val order = inOrder(inviteRepository)
        order.verify(inviteRepository).sweepExpiredInvites()
        order.verify(inviteRepository).pendingInviteDids()
    }

    @Test
    fun `with push-1 the pass closes every aged-out PENDING DIRECT DID, last and as a change`() = runTest {
        // Given one DID from each source, and two aged-out PENDING DIRECT DIDs
        routing.attributes = true
        givenSources(invite = listOf(WHISTLE_1, INVITE_1), conversation = listOf(DIRECT_1))
        routing.agedOutDids = listOf(AGED_OUT_1, AGED_OUT_2)

        // When
        val summary = useCase()

        // Then they go after every DID that still receives, as changes, which the writer closes
        assertEquals(listOf(WHISTLE_1, INVITE_1, DIRECT_1, AGED_OUT_1, AGED_OUT_2), routing.started)
        assertEquals(AdvertiseRequest.Changed, routing.requests[AGED_OUT_1])
        assertEquals(AdvertiseRequest.Changed, routing.requests[AGED_OUT_2])
        assertEquals(5, summary.total)
    }

    @Test
    fun `an aged-out DID that a source still lists keeps that source`() = runTest {
        // Given a DID both a live conversation and the aged-out list name
        routing.attributes = true
        givenSources(conversation = listOf(DIRECT_1))
        routing.agedOutDids = listOf(DIRECT_1, AGED_OUT_1)

        // When
        useCase()

        // Then it is advertised once, as the conversation it still is
        assertEquals(listOf(DIRECT_1, AGED_OUT_1), routing.started)
        assertEquals(AdvertiseRequest.Listed(ReceiveDidSource.CONVERSATION), routing.requests[DIRECT_1])
    }

    @Test
    fun `a sweep that throws costs the pass nothing`() = runTest {
        // Given an invite store that fails the sweep
        routing.attributes = true
        whenever(inviteRepository.sweepExpiredInvites()).thenThrow(IllegalStateException("store unavailable"))
        givenSources(invite = listOf(INVITE_1), conversation = listOf(DIRECT_1))
        routing.agedOutDids = listOf(AGED_OUT_1)

        // When
        val summary = useCase()

        // Then
        assertEquals(listOf(INVITE_1, DIRECT_1, AGED_OUT_1), routing.started)
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 3, failed = 0, skipped = 0), summary)
    }

    // background delivery turned on again

    @Test
    fun `should run one pass at once for the connection`() = runTest {
        // Given
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1))

        // When
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // Then
        assertEquals(listOf(WHISTLE_1, DIRECT_1), routing.started)
        assertEquals(1, routing.conversationReads)
    }

    @Test
    fun `turning background delivery on again runs exactly one more pass on a push-1 connection`() = runTest {
        // Given the connection's pass is done
        routing.attributes = true
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // When the user turns background delivery on again
        turnedOn.tryEmit(Unit)
        runCurrent()

        // Then every DID is advertised once more, so its wake types come back on this connection
        assertEquals(listOf(WHISTLE_1, DIRECT_1, WHISTLE_1, DIRECT_1), routing.started)
        assertEquals(2, routing.conversationReads)
    }

    @Test
    fun `a level the main device told that moves runs one more pass, and the same one again runs none`() = runTest {
        routing.attributes = true
        givenSources(conversation = listOf(DIRECT_1))
        val told = StoredMainDeviceLevel(UserPreferences(FakeKeyValueStore()))
        val linked = ReadvertiseReceiveDidsUseCase(
            inviteRepository = inviteRepository,
            mediatorRoutingRepository = routing,
            webSocketRepository = webSocketRepository,
            backgroundDeliverySetting = setting,
            mailboxDids = mailboxDids,
            settleMainSocket = { settler },
            mainLevel = { told },
        )
        backgroundScope.launch { linked.readvertiseUntilCancelled() }
        runCurrent()

        told.remember(PrivacyLevel.MAXIMUM, 1)
        runCurrent()
        told.remember(PrivacyLevel.MAXIMUM, 2)
        runCurrent()

        assertEquals(listOf(DIRECT_1, DIRECT_1), routing.started)
    }

    @Test
    fun `turning background delivery on again runs no pass without push-1`() = runTest {
        // Given a connection whose advertises carry no wake
        givenSources(conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // When
        turnedOn.tryEmit(Unit)
        runCurrent()

        // Then only the connection's own pass ran
        assertEquals(listOf(DIRECT_1), routing.started)
        assertEquals(1, routing.conversationReads)
    }

    @Test
    fun `a switch turned on during a pass gets one more pass after it, never beside it`() = runTest {
        // Given the connection's pass waiting on the mediator
        routing.attributes = true
        givenSources(conversation = listOf(DIRECT_1))
        routing.outcome = { did -> routing.gate(did).await() }
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // When the switch is turned on twice meanwhile
        turnedOn.tryEmit(Unit)
        runCurrent()
        turnedOn.tryEmit(Unit)
        runCurrent()

        // Then no second pass starts beside the first
        assertEquals(1, routing.conversationReads)
        assertEquals(1, routing.maxInFlight)

        // When the first pass ends
        routing.gate(DIRECT_1).complete(Result.Success(Unit))
        runCurrent()

        // Then the two turns cost one more pass, after it
        assertEquals(2, routing.conversationReads)
        assertEquals(listOf(DIRECT_1, DIRECT_1), routing.started)
        assertEquals(1, routing.maxInFlight)
    }

    @Test
    fun `an invite nobody answered is closed once all that waited has come, and the main socket let go`() = runTest {
        // Given an unanswered invite on the main socket and one on a mailbox
        mailboxDids.held = setOf(DIRECT_1)
        val asked = mutableListOf<List<Boolean>>()
        whenever(inviteRepository.dropUnansweredInvites(any(), any())).doSuspendableAnswer { invocation ->
            val receivedOn = invocation.getArgument<suspend (String) -> Boolean>(1)
            asked += listOf(receivedOn(INVITE_1), receivedOn(DIRECT_1))
            if (asked.size == 1) listOf(INVITE_1) else emptyList()
        }
        routing.attributes = true
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }

        // When / Then - not while the queue of the mediator is still coming in, however long that takes
        advanceTimeBy(10 * AppConstants.Invite.DRAIN_SETTLE_MS)
        runCurrent()
        assertEquals(emptyList<List<Boolean>>(), asked)
        verify(settler, never()).invoke()
        whenever(webSocketRepository.hasReceivedAllBefore(any())).thenReturn(true)
        advanceTimeBy(AppConstants.Invite.DRAIN_SETTLE_MS)
        runCurrent()
        assertEquals(listOf(listOf(true, false)), asked)
        assertEquals(AdvertiseRequest.Changed, routing.requests[INVITE_1])
        verify(settler).invoke()

        // A DID that is left may have come to only wait, so the demand is asked again with nothing dropped
        advanceTimeBy(2 * 60 * 60 * 1_000L)
        verify(settler, atLeast(2)).invoke()
    }

    // the daily pass

    @Test
    fun `a socket that stays up for 25 hours re-advertises once more`() = runTest {
        // Given the connection's own pass is done
        givenSources(invite = listOf(INVITE_1), conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()
        assertEquals(listOf(INVITE_1, DIRECT_1), routing.started)

        // When the socket has been up for 25 h, which is past the interval plus its whole jitter
        testScheduler.advanceTimeBy(25 * HOUR_MS)
        runCurrent()

        // Then every DID went out once more, and the next pass is still a day away
        assertEquals(listOf(INVITE_1, DIRECT_1, INVITE_1, DIRECT_1), routing.started)
        assertEquals(2, routing.conversationReads)
    }

    @Test
    fun `the daily pass does not run before a day is up`() = runTest {
        givenSources(conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        testScheduler.advanceTimeBy(24 * HOUR_MS - 1)
        runCurrent()

        assertEquals(listOf(DIRECT_1), routing.started)
    }

    @Test
    fun `a socket that stays up for a week re-advertises every day`() = runTest {
        givenSources(conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // Each pass comes 24 to 25 h after the last, so 7 days hold 6 or 7 more
        testScheduler.advanceTimeBy(7 * 24 * HOUR_MS)
        runCurrent()

        assertTrue(routing.started.size - 1 in 6..7)
    }

    @Test
    fun `a disconnect cancels the daily pass`() = runTest {
        // Given a connection's run, as the initializer's collectLatest cancels it
        givenSources(conversation = listOf(DIRECT_1))
        val run = backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        // When the connection ends and a week goes by
        run.cancel()
        runCurrent()
        testScheduler.advanceTimeBy(7 * 24 * HOUR_MS)
        runCurrent()

        // Then nothing but the connect-time pass was sent
        assertEquals(listOf(DIRECT_1), routing.started)
    }

    @Test
    fun `a DID no source lists never goes out in the daily pass, whistle accounts among them`() = runTest {
        // Given a whistle account, which the repositories leave out of every source
        givenSources(invite = listOf(INVITE_1), conversation = listOf(DIRECT_1))
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()

        testScheduler.advanceTimeBy(3 * 25 * HOUR_MS)
        runCurrent()

        assertTrue(routing.started.isNotEmpty())
        assertTrue(WHISTLE_2 !in routing.started)
    }

    @Test
    fun `the daily pass waits for the pass in hand, never running beside it`() = runTest {
        // Given the connect-time pass parked on the mediator past the day
        givenSources(conversation = listOf(DIRECT_1))
        routing.outcome = { did -> routing.gate(did).await() }
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()
        testScheduler.advanceTimeBy(25 * HOUR_MS)
        runCurrent()

        // Then the daily pass has not started beside it
        assertEquals(1, routing.conversationReads)
        assertEquals(1, routing.maxInFlight)

        // When the first pass ends
        routing.gate(DIRECT_1).complete(Result.Success(Unit))
        runCurrent()

        // Then the daily one follows
        assertEquals(2, routing.conversationReads)
        assertEquals(1, routing.maxInFlight)
    }

    @Test
    fun `a switch turned on during the daily pass gets its pass after it, never beside it`() = runTest {
        // Given the daily pass parked on the mediator, the connect-time pass done
        routing.attributes = true
        givenSources(conversation = listOf(DIRECT_1))
        routing.outcome = { did ->
            if (routing.conversationReads >= 2) routing.gate(did).await() else Result.Success(Unit)
        }
        backgroundScope.launch { useCase.readvertiseUntilCancelled() }
        runCurrent()
        testScheduler.advanceTimeBy(25 * HOUR_MS)
        runCurrent()
        assertEquals(2, routing.conversationReads)

        // When the switch is turned on meanwhile
        turnedOn.tryEmit(Unit)
        runCurrent()

        // Then no pass starts beside the daily one
        assertEquals(2, routing.conversationReads)
        assertEquals(1, routing.maxInFlight)

        // When the daily pass ends
        routing.gate(DIRECT_1).complete(Result.Success(Unit))
        runCurrent()

        // Then the switch's pass follows
        assertEquals(3, routing.conversationReads)
        assertEquals(1, routing.maxInFlight)
    }

    // failures stay contained

    @Test
    fun `should keep advertising after one DID fails`() = runTest {
        // Given the mediator never ACKs the first DID
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1, GROUP_1))
        routing.outcome = { did ->
            if (did == WHISTLE_1) Result.Error(AppError.NetworkError("Timeout waiting for server ACK")) else Result.Success(Unit)
        }

        // When
        val summary = useCase()

        // Then one unreachable DID costs the others nothing
        assertEquals(listOf(WHISTLE_1, DIRECT_1, GROUP_1), routing.started)
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 3, failed = 1, skipped = 0), summary)
    }

    @Test
    fun `should keep advertising the other DIDs when one advertise throws`() = runTest {
        // Given an advertiser that throws for the first DID instead of returning an error
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1, GROUP_1))
        routing.outcome = { did ->
            if (did == WHISTLE_1) throw IllegalStateException("advertiser broke") else Result.Success(Unit)
        }

        // When
        val summary = useCase()

        // Then the throw is counted and does not cancel its siblings or escape the pass
        assertEquals(listOf(WHISTLE_1, DIRECT_1, GROUP_1), routing.started)
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 3, failed = 1, skipped = 0), summary)
    }

    @Test
    fun `should count a stray cancellation from an advertise as a failure`() = runTest {
        // Given an advertiser that leaks a timeout-style cancellation while the pass is still live
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1))
        routing.outcome = { did ->
            if (did == WHISTLE_1) throw CancellationException("stray timeout") else Result.Success(Unit)
        }

        // When
        val summary = useCase()

        // Then
        assertEquals(listOf(WHISTLE_1, DIRECT_1), routing.started)
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 2, failed = 1, skipped = 0), summary)
    }

    @Test
    fun `should keep going when the conversation source cannot be read`() = runTest {
        // Given an unreadable database
        givenSources(invite = listOf(WHISTLE_1, INVITE_1))
        routing.conversationFailure = IllegalStateException("database closed")

        // When
        val summary = useCase()

        // Then
        assertEquals(listOf(WHISTLE_1, INVITE_1), routing.started)
        assertEquals(2, summary.total)
    }

    // concurrency and stopping

    @Test
    fun `should never have more than four advertises in flight`() = runTest {
        // Given ten DIDs whose advertises park until released
        val dids = (1..10).map { "did:peer:2.Ez6LSconversation$it" }
        givenSources(conversation = dids)
        routing.outcome = { did -> routing.gate(did).await() }

        // When
        val pass = async { useCase() }
        runCurrent()

        // Then four start, in list order, and the rest wait for a free slot
        assertEquals(dids.take(4), routing.started)
        assertEquals(4, routing.inFlight)

        // And each finished advertise lets exactly one more start
        for (index in dids.indices) {
            routing.gate(dids[index]).complete(Result.Success(Unit))
            runCurrent()
            assertEquals(minOf(dids.size, index + 5), routing.started.size)
        }
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 10, failed = 0, skipped = 0), pass.await())
        assertEquals(dids, routing.started)
        assertEquals(4, routing.maxInFlight)
    }

    @Test
    fun `should stop starting advertises once the connection drops`() = runTest {
        // Given six DIDs, four of them in flight
        val dids = (1..6).map { "did:peer:2.Ez6LSconversation$it" }
        givenSources(conversation = dids)
        routing.outcome = { did -> routing.gate(did).await() }
        val pass = async { useCase() }
        runCurrent()

        // When the connection drops and a slot frees up
        connected.value = false
        routing.gate(dids[0]).complete(Result.Success(Unit))
        runCurrent()

        // Then nothing new starts; the next connect runs a fresh pass
        assertEquals(dids.take(4), routing.started)
        dids.drop(1).take(3).forEach { routing.gate(it).complete(Result.Success(Unit)) }
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 6, failed = 0, skipped = 2), pass.await())
        assertEquals(dids.take(4), routing.started)
    }

    @Test
    fun `should advertise nothing when the connection is already down`() = runTest {
        // Given
        givenSources(invite = listOf(WHISTLE_1), conversation = listOf(DIRECT_1))
        connected.value = false

        // When
        val summary = useCase()

        // Then
        assertTrue(routing.started.isEmpty())
        assertEquals(ReadvertiseReceiveDidsUseCase.Summary(total = 2, failed = 0, skipped = 2), summary)
    }

    @Test
    fun `should stop advertising when the pass is cancelled`() = runTest {
        // Given six DIDs, four of them parked mid-advertise
        val dids = (1..6).map { "did:peer:2.Ez6LSconversation$it" }
        givenSources(conversation = dids)
        routing.outcome = { did -> routing.gate(did).await() }
        val pass = launch { useCase() }
        runCurrent()
        assertEquals(4, routing.inFlight)

        // When the caller abandons the pass, as collectLatest does on a reconnect flap
        pass.cancel()
        advanceUntilIdle()

        // Then the in-flight advertises are cancelled and no further one starts
        assertTrue(pass.isCancelled)
        assertEquals(0, routing.inFlight)
        assertEquals(dids.take(4), routing.started)
    }

    private suspend fun givenSources(
        invite: List<String> = emptyList(),
        conversation: List<String> = emptyList(),
    ) {
        if (invite.isNotEmpty()) whenever(inviteRepository.pendingInviteDids()).thenReturn(invite)
        routing.conversationDids = conversation
    }

    /**
     * Records which DIDs were advertised, in start order, and how many were in flight at once.
     * [outcome] decides each advertise; [gate] parks one until the test completes it.
     */
    private class RecordingRoutingRepository : MediatorRoutingRepository {
        var conversationDids: List<String> = emptyList()
        var conversationFailure: Exception? = null
        var outcome: suspend (String) -> Result<Unit> = { Result.Success(Unit) }

        /** Whether the connection's session lists `push/1`. */
        var attributes = false
        var agedOutDids: List<String> = emptyList()

        /** One per pass: every pass reads the conversation source once. */
        var conversationReads = 0
            private set
        var agedOutReads = 0
            private set

        val started = mutableListOf<String>()

        /** The request each DID was advertised with. */
        val requests = mutableMapOf<String, AdvertiseRequest>()
        var inFlight = 0
            private set
        var maxInFlight = 0
            private set

        private val gates = mutableMapOf<String, CompletableDeferred<Result<Unit>>>()

        fun gate(did: String): CompletableDeferred<Result<Unit>> = gates.getOrPut(did) { CompletableDeferred() }

        override suspend fun conversationReceiveDids(): List<String> {
            conversationReads++
            conversationFailure?.let { throw it }
            return conversationDids
        }

        override suspend fun endedGroupReceiveDids(): List<String> = emptyList()

        override suspend fun waitingReceiveDids(ageMs: Long): List<String> = emptyList()

        override suspend fun scansEndAt(): List<Long> = emptyList()

        override suspend fun agedOutPendingDids(): List<String> {
            agedOutReads++
            return agedOutDids
        }

        override fun advertisesAttributes(): Boolean = attributes

        override suspend fun advertise(did: String, request: AdvertiseRequest): Result<Unit> {
            started += did
            requests[did] = request
            inFlight++
            maxInFlight = maxOf(maxInFlight, inFlight)
            try {
                return outcome(did)
            } finally {
                inFlight--
            }
        }
    }

    private companion object {
        const val HOUR_MS = 60L * 60 * 1_000
        const val WHISTLE_1 = "did:peer:2.Ez6LSwhistle1"
        const val WHISTLE_2 = "did:peer:2.Ez6LSwhistle2"
        const val INVITE_1 = "did:peer:2.Ez6LSinvite1"
        const val DIRECT_1 = "did:peer:2.Ez6LSdirect1"
        const val GROUP_1 = "did:peer:2.Ez6LSgroup1"
        const val AGED_OUT_1 = "did:peer:2.Ez6LSagedOut1"
        const val AGED_OUT_2 = "did:peer:2.Ez6LSagedOut2"
    }
}
