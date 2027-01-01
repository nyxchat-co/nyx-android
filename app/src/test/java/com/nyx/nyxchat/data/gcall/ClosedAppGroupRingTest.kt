package com.nyx.nyxchat.data.gcall

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.call.AndroidCallSurface
import com.nyx.nyxchat.data.call.CallAudio
import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallEngagement
import com.nyx.nyxchat.data.call.CallFrameHandler
import com.nyx.nyxchat.data.call.CallMediaEngine
import com.nyx.nyxchat.data.call.CallNotifications
import com.nyx.nyxchat.data.call.CallRinger
import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.call.CallSignalCodec
import com.nyx.nyxchat.data.call.CallSystem
import com.nyx.nyxchat.data.call.GroupCallRingNotifier
import com.nyx.nyxchat.data.call.RingPresenter
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.diag.DiagRingWait
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.repository.WebSocketRepositoryImpl
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRoute
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.data.tor.RingTorWarmup
import com.nyx.nyxchat.data.websocket.AckTracker
import com.nyx.nyxchat.data.websocket.MediatorDial
import com.nyx.nyxchat.data.websocket.MediatorSocketDialer
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.data.websocket.control.ControlCorrelator
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.NoEngagedCallHook
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.call.CallEnvironment
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledSync
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.control.handler.IncomingControlFrameHandler
import com.nyx.nyxchat.domain.control.handler.IncomingGroupCallHandler
import com.nyx.nyxchat.domain.control.handler.IncomingMessageDeleteHandler
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallCodec
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallEndCheck
import com.nyx.nyxchat.domain.gcall.GroupCallGatePort
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallPeek
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallStart
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.group.handler.IncomingGroupMessageHandler
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.notification.IncomingNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.websocket.WebSocketInitializer
import com.nyx.nyxchat.domain.websocket.usecase.ConnectWebSocketUseCase
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.testKeys
import com.nyx.nyxchat.ui.gcall.GroupCallActivity
import com.nyx.nyxchat.ui.notification.AppLanguageStrings
import com.nyx.nyxchat.ui.notification.NotificationChannelRegistry
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.ui.notification.SystemIncomingNotifier
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import uniffi.navia_core.DiagCode
import java.time.Duration

/**
 * A group call that wakes a closed app, from the ring wake to the join, in a process that the main screen never opened in: the wake, the
 * answer and the PIN on the call screen, and then the frames of the mediator's two lanes over one fake socket.
 *
 * Real: the session, the socket with its inbound pipeline, the call machine, the takeover, the announcer and what they put on the
 * phone. Stood in for: Navia, whose packed text is the plain one here, the database and the media.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ClosedAppGroupRingTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /** The mediator's side of the socket. */
    private class Mediator : MediatorSocketDialer {
        /** The deliveries the phone settled. */
        val acked = mutableListOf<String>()
        var reachable = true
        private lateinit var toPhone: WebSocketListener
        private val socket: WebSocket = mock { on { send(any<String>()) } doAnswer { received(JSONObject(it.getArgument<String>(0))) } }

        override suspend fun prepare(attempt: Int) = object : MediatorDial {
            override val route = MediatorRoute.CLEARNET

            override fun open(listener: WebSocketListener): WebSocket {
                toPhone = listener
                if (!reachable) return socket
                listener.onOpen(socket, mock())
                write("""{"type":"https://didcomm.org/navia/1.0/hello","challenge":"Y2hhbGxlbmdlLTE"}""")
                return socket
            }
        }

        override fun onAuthenticated() = Unit

        private fun received(frame: JSONObject): Boolean {
            when (frame.getString("type").substringAfterLast('/')) {
                "auth" -> write(plain(DidCommTypes.ACK, BuildConfig.FIXED_MEDIATOR_DID, SOCKET, """{"ids":["${frame.getString("id")}"],"session":{"nonce":"nxOV5L-Q5IU1RQVVwZqaVg","features":[]}}"""))
                "ack" -> frame.getJSONObject("body").getJSONArray("ids").let { ids -> repeat(ids.length()) { acked += ids.getString(it) } }
            }
            return true
        }

        fun write(frame: String) = toPhone.onMessage(socket, frame)

        fun closes() = toPhone.onFailure(socket, java.io.IOException(), null)
    }

    /** A process that a push started. */
    private class Phone(private val test: TestScope) {
        val mediator = Mediator()
        private val app: Application = RuntimeEnvironment.getApplication()
        private val now get() = WALL + test.testScheduler.currentTime

        private val navia: NaviaManager = mock {
            onBlocking { packDirect(any(), any(), any()) } doSuspendableAnswer { it.getArgument(0) }
            onBlocking { packDirectIfOpen(any(), any(), any()) } doSuspendableAnswer { it.getArgument(0) }
            onBlocking { isWhistleDidIfOpen(any()) } doReturn false
            onBlocking { isMailboxDidIfOpen(any()) } doReturn false
            onBlocking { unpackIfOpen(any()) } doSuspendableAnswer {
                with(JSONObject(it.getArgument<String>(0))) { unpackedOf(getString("id"), getString("type"), getJSONObject("body").toString(), getString("from"), listOf(getJSONArray("to").getString(0))) }
            }
        }
        private val mediatorDids: MediatorDidRepository = mock {
            onBlocking { getOwnMediatorDid() } doReturn SOCKET
            onBlocking { getOrCreateOwnMediatorDid() } doReturn SOCKET
        }
        private val journal: InboxJournalDao = mock {
            onBlocking { admit(any()) } doSuspendableAnswer { InboxAdmission(it.getArgument(0), isNew = true) }
            onBlocking { markDone(any()) } doReturn 1
        }
        private val correlator = ControlCorrelator()
        private val keyGate = KeyGate()

        private val socket: WebSocketManager = WebSocketManager(
            okHttpClient = mock(),
            userPreferences = mock(),
            naviaManager = navia,
            mediatorDidRepository = mediatorDids,
            inboxJournalDao = { journal },
            ackTracker = AckTracker(),
            controlCorrelator = correlator,
            lockDeadlineCheck = { false },
            engagedCallHook = NoEngagedCallHook(),
            keyGate = keyGate,
            isInForeground = { inFront },
            coroutineScope = test.backgroundScope,
            wallClockMs = { now },
            elapsedRealtimeMs = { test.testScheduler.currentTime },
            dialer = mediator,
            callFrames = { callFrames },
        )
        private val repository = WebSocketRepositoryImpl(socket) { mock() }
        private val disconnect = DisconnectWebSocketUseCase(repository, mock())

        val session: AuthenticationStateManager = AuthenticationStateManager(
            naviaInitializer = mock { onBlocking { initializeForAuthenticatedUser() } doReturn true },
            disconnectWebSocketUseCase = { disconnect },
            removePushRegistration = { mock() },
            requestNotificationPermission = mock { onBlocking { invoke(any()) } doReturn RequestNotificationPermissionUseCase.Result.NotNeeded },
            clearIncomingNotifications = mock(),
            engagedCallHook = NoEngagedCallHook(),
            appLockCleanups = { emptySet() },
            attachmentTransfers = { mock() },
            keyGate = keyGate,
            databaseLock = mock(),
            workHold = BackupWorkHold(),
            stayConnected = com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository(),
            chooseInitialLevel = { com.nyx.nyxchat.domain.tor.chosenLevel() },
            webSocketInitializer = { initializer },
        )

        /** Built when something of the process asks for it, as Hilt builds it. */
        private val initializer by lazy {
            WebSocketInitializer(
                authStateManager = session,
                connectWebSocketUseCase = ConnectWebSocketUseCase(repository) { mock { onBlocking { invoke() } doReturn true } },
                disconnectWebSocketUseCase = disconnect,
                webSocketRepository = repository,
                incomingInvitationHandler = { mock() },
                incomingChatMessageHandler = { mock() },
                incomingGroupMessageHandler = { mock<IncomingGroupMessageHandler> { onBlocking { handleMessage(any()) } doReturn false } },
                incomingWhistleMessageHandler = { mock() },
                incomingDeliveredReceiptHandler = { mock() },
                incomingAttachmentMessageHandler = { mock() },
                incomingFetchStatusHandler = { mock() },
                incomingControlFrameHandler = { controlFrames },
                retryFailedMessagesUseCase = { mock() },
                retryPendingGroupFramesUseCase = { mock() },
                flushControlOutboxUseCase = { mock() },
                resumeUnconfirmedInviteAcceptsUseCase = { mock() },
                whistleLinks = { mock() },
                readvertiseReceiveDidsUseCase = { mock() },
                ratchetSessions = { mock() },
                syncPushRegistrationUseCase = { mock() },
                paySession = { mock() },
                freeMonth = { com.nyx.nyxchat.domain.pay.FreeMonth.None },
                notificationPermissionPrompter = NotificationPermissionRequester(),
                coroutineScope = test.backgroundScope,
            )
        }

        /** The call screen or another one of the app is in front. */
        private var inFront = true

        private val environment = object : CallEnvironment {
            override fun keysOpen() = session.isAuthenticated.value
            override fun sessionUsable() = session.isAuthenticated.value
            override fun keyguardLocked() = false
            override fun inForeground() = inFront
            override fun usesTor() = false
            override fun microphoneGranted() = true
            override fun otherCallEngaged() = false
        }

        private val strings = AppLanguageStrings(app)
        private val callRinger = CallRinger(app)
        private val notifier = SystemIncomingNotifier(app, NotificationIntents(app), strings)
        private val notifications = CallNotifications(app, strings, NotificationIntents(app))
        private val engagement = CallEngagement()
        private val presenter = RingPresenter(app, { notifications }, callRinger, mock(), engagement)
        private val surface = AndroidCallSurface(app, { notifications }, { socket }, presenter, engagement, mock(), notifier)
        val engine: CallMediaEngine = mock()
        val torWarmup: RingTorWarmup = mock()
        private val runtime = CallRuntime(
            environment = environment,
            clock = { test.testScheduler.currentTime },
            seen = mock(),
            engine = { engine },
            sender = mock(),
            ice = mock(),
            log = mock { onBlocking { failInterrupted() } doReturn emptyList() },
            peers = mock(),
            surface = { surface },
            engagement = engagement,
            auth = { session },
            control = MediatorControlClient(correlator, { socket }, navia, mediatorDids) { false },
            routeStore = MediatorRouteStore(FakeKeyValueStore()),
            torWarmup = torWarmup,
            navia = navia,
            mailboxes = { mock() },
            handled = { CallHandledSync.None },
            system = {
                mock<CallSystem> {
                    on { audio } doReturn emptyFlow<CallAudio>()
                    on { systemMuted } doReturn emptyFlow()
                }
            },
            videoPictures = { mock() },
            deviceSignals = mock(),
            announcer = { announcer },
            scope = test.backgroundScope,
        )

        private val known = mutableMapOf<String, GroupCall>()
        private val calls: GroupCallRepository = mock {
            onBlocking { get(any()) } doSuspendableAnswer { known[it.getArgument(0)] }
            onBlocking { record(any(), any(), any(), any(), any()) } doSuspendableAnswer {
                val start = it.getArgument<GroupCallStart>(0)
                GroupCall(start.callId, start.groupId, it.getArgument(1), start.media, GroupCallStatus.LIVE, start.secret, it.getArgument(3), it.getArgument(2), null, it.getArgument(4), null).also { call -> known[call.callId] = call }
            }
        }
        private val conversations: ConversationDao = mock { onBlocking { getConversationById(GROUP) } doReturn ConversationEntity(id = GROUP, displayName = "G", participants = "[]", timestamp = 0, type = "GROUP") }
        private val members: GroupMemberDao = mock {
            onBlocking { getOurGroupDid(GROUP) } doReturn US
            onBlocking { getMemberCount(GROUP) } doReturn 3
        }
        private val groups: GroupRepository = mock { on { getGroupMembers(GROUP) } doReturn flowOf(listOf(mock(), mock(), mock())) }
        private val controller: GroupCallController = mock { on { state } doReturn MutableStateFlow(GroupCallState()) }
        private val gate: GroupCallGatePort = mock { onBlocking { peek(any(), any(), any()) } doReturn GroupCallPeek(2) }
        private val endCheck = GroupCallEndCheck({ controller }, test.backgroundScope)
        private val clock = StorageClock { now }
        private val ringer = GroupCallRingNotifier(app, notifications, presenter) { runtime }
        private val takeover = GroupRingTakeover({ runtime }, environment, calls, { conversations }, { members }, { CallDevices.None }, gate, endCheck, ringer, engagement, { repository }, test.backgroundScope, { test.testScheduler.currentTime }, clock)
        private val announcer: GroupCallAnnouncerImpl = GroupCallAnnouncerImpl({ groups }, { conversations }, ringer, { true }, engagement, gate, takeover, mock<IncomingNotifier>(), test.backgroundScope) { now }

        private val callFrames = CallFrameHandler(navia, CallSignalCodec(), mock(), { runtime }, { announcer }, { mock() })
        private val sender: ControlFrameSender = mock {
            onBlocking { resolve(THEM) } doReturn ControlFrameSender.Resolved(Conversation(GROUP, "G", emptyList(), null, 0, false, 0, 0, ConversationType.GROUP, ConversationStatus.ACTIVE, null), US)
        }
        private val messageDelete: IncomingMessageDeleteHandler = mock { onBlocking { handleMessage(any()) } doReturn false }
        private val controlFrames = IncomingControlFrameHandler(
            mock(), mock(), mock(), mock(), messageDelete, mock(), mock(), mock(), mock(), mock(),
            IncomingGroupCallHandler(sender, calls, announcer, { controller }, endCheck, mock(), clock),
            mock(), mock(), mock(), mock(),
        )

        val ringing get() = ringer.ringing.value

        init {
            NotificationChannelRegistry(app, strings).register()
            shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            app.getSystemService(NotificationManager::class.java).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            session.setSetupCompletedState(true)
            pass(0)
        }

        suspend fun wake(id: Long) {
            runtime.handle(CallEvent.RingWake(now, null, id))
            pass(500)
        }

        /** The wake of the call's start, which the mediator sends as for any message. */
        fun messageWake() {
            notifier.notifyWake(setOf(NotificationKind.CHAT))
            pass(2_000)
        }

        suspend fun cancelled(id: Long) {
            runtime.handle(CallEvent.RingCancelled(id))
            pass(1_000)
        }

        suspend fun decline() {
            runtime.handle(CallEvent.Decline)
            pass(1_000)
        }

        /** The connection is lost, and none comes after it. */
        fun socketGoes() {
            mediator.reachable = false
            mediator.closes()
            pass(0)
        }

        /** The categories of the notices in the shade. */
        fun notices(): List<String> = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.category }.filter { it != Notification.CATEGORY_CALL }

        suspend fun answer() {
            runtime.handle(CallEvent.AnswerTapped)
            pass(500)
        }

        /** What the PIN pad of the call screen does once the PIN is right. */
        suspend fun pin() {
            keyGate.load(testKeys())
            session.onLoginSuccess()
            runtime.handle(CallEvent.PinVerified)
            pass(500)
        }

        /** The ring of [callId], whose wake named [ringId], and its start, in the order an iPhone's reach the phone. */
        fun callArrives(callId: String, ringId: Long = 1) {
            val ring = plain(DidCommTypes.GCALL_RING, THEM, US, """{"group_id":"$GROUP","call_id":"$callId"}""")
            mediator.write("""{"delivery_id":"ring $callId","lane":"call","age_ms":1200,"ring_id":"${"%016x".format(ringId)}","json":$ring}""")
            pass(1_000)
            startArrives(callId)
        }

        fun startArrives(callId: String) {
            val start = GroupCallCodec.startFrameOf(GroupCallStart(GROUP, callId, ByteArray(32), GroupCallMedia.AUDIO), THEM, US)
            mediator.write("""{"delivery_id":"start $callId","received_at":${now - 1_000},"json":$start}""")
            pass(1_000)
        }

        /** The calls whose window was asked to open and join. */
        fun joins(): List<String> = generateSequence { shadowOf(app).nextStartedActivity }
            .filter { it.component?.className == GroupCallActivity::class.java.name && it.action == null }
            .mapNotNull { screen -> screen.extras?.keySet()?.firstNotNullOfOrNull { key -> screen.getStringExtra(key)?.takeIf(GroupCallCodec::isCallId) } }
            .toList()

        /** Another app comes in front. */
        fun goesBehind() {
            inFront = false
        }

        fun pass(ms: Long) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
            test.advanceTimeBy(ms)
            test.runCurrent()
        }
    }

    @Test
    fun `a call answered with the PIN from a closed app is joined, and the next one rings with the app behind`() = runTest {
        val phone = Phone(this)

        phone.wake(1)
        verify(phone.torWarmup, never()).start()
        phone.answer()
        verify(phone.torWarmup).start()
        verify(phone.engine, never()).preload()
        clearInvocations(phone.torWarmup)
        DiagLog.drain()
        phone.pin()
        verify(phone.engine).preload()
        phone.callArrives(FIRST)

        assertEquals("the ring and the start are settled", listOf("ring $FIRST", "start $FIRST"), phone.mediator.acked)
        assertEquals("the call is joined", listOf(FIRST), phone.joins())
        verify(phone.torWarmup).end()
        assertEquals(
            listOf(DiagRingWait.CONNECTED, DiagRingWait.READ),
            DiagLog.drain().first.filter { it.code == DiagCode.CALL_SETUP }.map { it.fields.first().value.toInt() },
        )

        phone.goesBehind()
        phone.wake(2)
        phone.callArrives(SECOND, ringId = 2)

        assertEquals("the next start is settled", "start $SECOND", phone.mediator.acked.last())
        assertEquals("the next call rings", setOf(SECOND), phone.ringing)
    }

    @Test
    fun `a group call that rings from its start is missed once another ring is answered`() = runTest {
        val phone = Phone(this)
        phone.pin()
        phone.startArrives(FIRST)
        assertEquals(setOf(FIRST), phone.ringing)

        phone.wake(2)
        phone.answer()

        assertEquals(emptySet<String>(), phone.ringing)
        assertEquals(listOf(Notification.CATEGORY_MISSED_CALL), phone.notices())
    }

    @Test
    fun `the message wake of a call shows nothing beside its ring, and is left only where nothing else tells of it`() {
        val message = Notification.CATEGORY_MESSAGE
        val missed = Notification.CATEGORY_MISSED_CALL
        val ends = mapOf<Pair<String, List<String>>, suspend Phone.() -> Unit>(
            ("declined" to listOf(message)) to { decline() },
            ("missed" to listOf(missed)) to { pass(51_000) },
            ("cancelled" to listOf(missed)) to { cancelled(1) },
            ("answered and joined" to emptyList<String>()) to {
                answer()
                pin()
                callArrives(FIRST)
            },
            ("answered, and never connected" to listOf(missed)) to {
                mediator.reachable = false
                answer()
                pin()
                pass(20_000)
            },
        )
        for ((end, comesToIt) in ends) {
            for (wakeFirst in listOf(true, false)) {
                runTest {
                    val case = "${end.first}, message wake first: $wakeFirst"
                    val phone = Phone(this)
                    if (wakeFirst) phone.messageWake()
                    phone.wake(1)
                    if (!wakeFirst) phone.messageWake()
                    assertEquals("$case, while it rings", emptyList<String>(), phone.notices())

                    phone.comesToIt()

                    assertEquals(case, end.second, phone.notices())
                    RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java).cancelAll()
                }
            }
        }
    }

    @Test
    fun `the message wake beside a declined ring of an open session is left, but for an app in front that is connected`() {
        class Case(val name: String, val behind: Boolean, val connected: Boolean, val left: Boolean)
        listOf(
            Case("behind, not connected", behind = true, connected = false, left = true),
            Case("behind, connected", behind = true, connected = true, left = true),
            Case("in front, not connected", behind = false, connected = false, left = true),
            Case("in front, connected", behind = false, connected = true, left = false),
        ).forEach { case ->
            runTest {
                val phone = Phone(this)
                phone.pin()
                if (case.behind) phone.goesBehind()
                if (!case.connected) phone.socketGoes()
                phone.wake(1)
                phone.messageWake()

                phone.decline()

                assertEquals(case.name, if (case.left) listOf(Notification.CATEGORY_MESSAGE) else emptyList(), phone.notices())
                RuntimeEnvironment.getApplication().getSystemService(NotificationManager::class.java).cancelAll()
            }
        }
    }

    private companion object {
        const val WALL = 1_800_000_000_000L
        const val SOCKET = "did:peer:2.socket"
        const val GROUP = "g1"
        const val US = "did:peer:2.us"
        const val THEM = "did:peer:2.them"
        const val FIRST = "3f2b8c1e-5a7d-4c9e-9b1a-0d4e6f8a2c10"
        const val SECOND = "6f1c2a7e-3b9d-4c51-9a0e-1d2f3b4c5d6e"

        /** A frame as Navia opens it. */
        fun plain(type: String, from: String, to: String, body: String) = """{"id":"${java.util.UUID.randomUUID()}","type":"$type","from":"$from","to":["$to"],"body":$body}"""
    }
}
