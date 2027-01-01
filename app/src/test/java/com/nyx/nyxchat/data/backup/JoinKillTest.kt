package com.nyx.nyxchat.data.backup

import android.content.Context
import com.nyx.nyxchat.data.attachments.transfer.transactionRunner
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OwnRootChats
import com.nyx.nyxchat.data.devices.OwnRoots
import com.nyx.nyxchat.data.devices.PreferenceJoinMarker
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.devices.StoredHistoryArrival
import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.local.preferences.asKeyValueStore
import com.nyx.nyxchat.data.sync.SyncApplier
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.data.sync.SyncStore
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.devices.DeviceBook
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.devices.FakeCloser
import com.nyx.nyxchat.domain.devices.FetchHistoryUseCase
import com.nyx.nyxchat.domain.devices.HistoryState
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.JoinConfirmation
import com.nyx.nyxchat.domain.devices.JoinProgress
import com.nyx.nyxchat.domain.devices.JoinStep
import com.nyx.nyxchat.domain.devices.LinkClock
import com.nyx.nyxchat.domain.devices.LinkCodec
import com.nyx.nyxchat.domain.devices.LinkEnvironment
import com.nyx.nyxchat.domain.devices.LinkFrames
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.LinkKeys
import com.nyx.nyxchat.domain.devices.LinkTransport
import com.nyx.nyxchat.domain.devices.ListSigner
import com.nyx.nyxchat.domain.devices.OwedHistory
import com.nyx.nyxchat.domain.devices.OwedUnlinks
import com.nyx.nyxchat.domain.devices.OwnList
import com.nyx.nyxchat.domain.devices.OwnLists
import com.nyx.nyxchat.domain.devices.SignedList
import com.nyx.nyxchat.domain.devices.SnapshotChunker
import com.nyx.nyxchat.domain.devices.SyncQueue
import com.nyx.nyxchat.domain.devices.UnfinishedJoin
import com.nyx.nyxchat.domain.devices.routesAt
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.onboarding.usecase.GetStartDestinationUseCase
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.WipeMarker
import com.nyx.nyxchat.domain.transfer.WipeNotice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

/** Where the process of a joining device ends, in the order of the join. */
enum class Kill {
    CODE,
    PAIRED,
    CHUNK,
    BEFORE_ROWS,
    ROWS_COMMITTED,
    SETTINGS_WRITTEN,
    FIRST_MINT,
    KEYS_SENT,
    LIST_FILED,
    LISTED,
    HISTORY,
}

/** What a person finds after the restart. */
enum class Found { NEW_CODE, WELCOME, HOME }

/**
 * Ends the process of a joining device after every step and starts it again over the same database and preferences. The process that
 * ends is abandoned where it stands, so none of its own cleanup runs. Only the wire, the wipe and the main device are played.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class JoinKillTest(private val kill: Kill, private val found: Found) {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var main: BackupKit
    private lateinit var disk: BackupKit
    private lateinit var preferences: UserPreferences
    private val scopes = mutableListOf<CoroutineScope>()
    private var vault = true
    private val left = CopyOnWriteArrayList<String>()
    private val erased = CompletableDeferred<WipeNotice?>()
    private var minted = 0

    @Before
    fun setUp() {
        main = BackupKit(tmp.newFolder("main"), prefs = FakePrefsStore(BackupPrefs(strings = mapOf("display_name" to "Ana"))))
        disk = BackupKit(tmp.newFolder("joiner"))
        Seed.populate(main, whistle = false, files = false)
        val store = RuntimeEnvironment.getApplication().getSharedPreferences("join-kill", Context.MODE_PRIVATE).asKeyValueStore()
        store.edit().clear().commit()
        preferences = UserPreferences(store)
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        main.close()
        disk.close()
    }

    /** One run of the app. It ends at [end] and does nothing after it. */
    private inner class Process(private val end: Kill?) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val ended = CompletableDeferred<Unit>()
        val marker = PreferenceJoinMarker(preferences)
        val book = object : DeviceBook by RoomDeviceBook(disk.database.deviceDao(), disk.database.transactionRunner()) {
            private val rooms = RoomDeviceBook(disk.database.deviceDao(), disk.database.transactionRunner())

            override suspend fun putOwnList(root: String, version: Long, tag: String, blob: ByteArray) {
                rooms.putOwnList(root, version, tag, blob)
                reach(Kill.LIST_FILED)
            }
        }
        val mainLevel = StoredMainDeviceLevel(preferences)
        private val clock = LinkClock { 0L }
        private val settings: SyncStore = mock {
            onBlocking { takeMainLevel(any(), any()) } doSuspendableAnswer {
                mainLevel.remember(PrivacyLevel.valueOf(it.getArgument<String>(0).uppercase()), it.getArgument(1))
                Unit
            }
        }
        private val applier = SyncApplier(disk.database.deviceDao(), DeviceDirectory(disk.database.deviceDao()), settings, others = { _, _ -> })
        val progress = JoinProgress(BackupWorkHold(), clock, marker, scope)
        private val roots = OwnRootChats(OwnRoots(disk.database.conversationDao(), disk.database.groupMemberDao()), disk.database.deviceDao())

        private val env: LinkEnvironment = mock {
            onBlocking { level() } doReturn PrivacyLevel.STANDARD
            on { deviceName() } doReturn "Computer"
            on { platform() } doReturn "desktop"
            on { cacheDirectory() } doReturn tmp.root
        }

        private val transport = object : LinkTransport {
            override suspend fun mintLinkDid() = "did:peer:link-${minted++}"

            override suspend fun mintLinkBundle(ourDid: String) = bundle()

            override suspend fun mintDeviceDid(conversation: String): String {
                reach(Kill.FIRST_MINT)
                return "did:peer:mine-${minted++}"
            }

            override fun deviceDidsKept(dids: List<String>) = Unit

            override suspend fun mintBundle(ourDid: String) = bundle()

            override suspend fun startSession(ourDid: String, peerDid: String, keys: InviteKeys) = true

            override suspend fun send(type: String, body: JSONObject, ourDid: String, peerDid: String): WireResult {
                if (body.toString() == LinkItems.leftBody().toString()) left += ourDid
                return WireResult.ACKED
            }

            override suspend fun retire(ourDid: String, peerDid: String) = Unit

            private fun bundle() = PeerBundle(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(PeerBundle.KEM_BYTES) { 3 }, 0)
        }

        private val queue = object : SyncQueue {
            override suspend fun queue(item: SyncItem) = Unit

            override suspend fun queueQuiet(item: SyncItem) = Unit

            override suspend fun flush() = Unit

            override suspend fun queueFor(ownDeviceId: String, items: List<SyncItem>): Boolean {
                if (items.map { it.t } == listOf(LinkItems.LEFT)) left += checkNotNull(book.ownDeviceById(ownDeviceId)).linkOurDid
                return true
            }

            override suspend fun queueForPerson(ownDeviceId: String, items: List<SyncItem>, onQueued: () -> Unit) = queueFor(ownDeviceId, items)

            override suspend fun queueForAlone(ownDeviceId: String, items: List<SyncItem>) = queueFor(ownDeviceId, items)

            override suspend fun snapshotBegins(ownDeviceId: String) = Unit

            override suspend fun nothingOwedTo(ownDeviceId: String) = true

            override suspend fun owedTo(ownDeviceId: String) = 0
        }

        private val signer = object : ListSigner {
            override suspend fun sign(root: String, version: Long, devices: List<Pair<String, ByteArray>>): SignedList = error("A linked device signs nothing")

            override suspend fun tag(blob: ByteArray) = "tag"
        }

        private val archive = BackupArchiveImpl(disk.exporter(), disk.importer())
        private val recovery = object : RestoreRecovery {
            override fun isPending() = disk.marker.isPending()

            override suspend fun recover() = archive.recoverInterruptedRestore()
        }

        private val snapshots = object : LinkArchive by archive {
            override suspend fun restoreLink(input: InputStream, key: ByteArray, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> {
                reach(Kill.BEFORE_ROWS)
                return archive.restoreLink(input, key, progress)
            }
        }

        private val leaver = DeviceLeaver { notice ->
            for (table in BackupKit.ALL_TABLES) disk.raw().execSQL("DELETE FROM $table")
            vault = false
            disk.setupComplete = false
            marker.clear()
            erased.complete(notice)
        }

        private val minter = DeviceMinter(roots, transport, book, queue, mock<MaxAnonymityMode> { on { isLevelChosen } doReturn true }, FakeCloser())
        private val confirmation = JoinConfirmation(env, book, roots, minter, queue)
        val join = JoinAccountUseCase(
            env, transport, book, snapshots, minter, signer, mock(), progress, mock(), marker,
            confirmation,
            UnfinishedJoin(book, transport, queue, OwedUnlinks(book, transport), disk.userRepository, recovery, { leaver }, marker, mainLevel, roots, confirmation),
            clock, BackupWorkHold(), scope,
        )

        private val pinProtector: PinProtector = mock {
            onBlocking { hasVault() } doAnswer { vault }
            onBlocking { hasCommittedVault() } doAnswer { vault && disk.setupComplete }
        }
        private val oldInstall: OldInstallProbe = mock { onBlocking { hasOldData() } doReturn false }
        private val wipeMarker: WipeMarker = mock { onBlocking { isSet() } doReturn false }
        private val startDestination = GetStartDestinationUseCase(disk.userRepository, pinProtector, oldInstall, mock(), mock(), wipeMarker, mock(), marker)

        init {
            disk.prefs.beforeWrite = { reach(Kill.ROWS_COMMITTED) }
            disk.beforeSave = { reach(Kill.SETTINGS_WRITTEN) }
        }

        private val auth: AuthenticationStateManager = mock {
            on { isAuthenticated } doReturn MutableStateFlow(true)
            on { isLocked } doReturn MutableStateFlow(false)
        }
        private val arrival = StoredHistoryArrival(preferences)
        private val fetch: FetchHistoryUseCase = mock {
            onBlocking { invoke(any(), any(), any(), any()) } doSuspendableAnswer {
                reach(Kill.HISTORY)
                arrival.markArrived()
                FetchHistoryUseCase.Outcome.Done
            }
        }
        private val history = OwedHistory(auth, progress, { book }, { disk.userRepository }, { arrival }, { fetch }, { routesAt() }, { emptyFlow() }, { 0L }, BackupWorkHold(), scope)

        /** The stage after the join; what is left of it goes on in every open session. */
        suspend fun bringHistory() {
            history.start()
            history.state.first { it == HistoryState.SETTLED }
        }

        suspend fun reach(step: Kill) {
            if (step != end) return
            ended.complete(Unit)
            awaitCancellation()
        }

        suspend fun runJoin() {
            val code = checkNotNull(LinkCodec.parse(checkNotNull(join.showCode())))
            reach(Kill.CODE)
            join.onLink(code.did, MAIN_LINK, LinkFrames.Link(code.nonce, "Phone"))
            // The main device tells its level ahead of the snapshot
            applier.apply(MAIN_LINK, code.did, SyncWire.body(listOf(SyncItem.Settings(System.currentTimeMillis(), null, "standard"))))
            assertEquals(PrivacyLevel.STANDARD, mainLevel.level)
            reach(Kill.PAIRED)
            val snapshot = ByteArrayOutputStream()
            BackupArchiveImpl(main.exporter(), main.importer()).createLink(snapshot, LinkKeys.snapshotKey(code.nonce)) {}
            for ((index, chunk) in SnapshotChunker.split("s1", snapshot.toByteArray(), chunkBytes = snapshot.size() / 3).withIndex()) {
                join.onSnapshot(chunk)
                if (index == 1) reach(Kill.CHUNK)
            }
            while (book.thisDeviceRoots().isEmpty()) {
                check(progress.step.value != JoinStep.FAILED) { "The snapshot was not filed" }
                delay(POLL_MS)
            }
            reach(Kill.KEYS_SENT)
            val root = book.thisDeviceRoots().first()
            join.onLists(OwnLists(listOf(OwnList(root, listNaming(root, checkNotNull(book.thisDeviceDid(root))))), emptyList()))
            progress.step.first { it == JoinStep.DONE }
            reach(Kill.LISTED)
            bringHistory()
        }

        suspend fun open(): Found {
            val start = startDestination()
            if (start.destination == StartDestination.WELCOME) return Found.WELCOME
            if (!start.joinPending || !join.isPending()) return Found.HOME
            if (join.showCode() != null) return Found.NEW_CODE
            assertEquals(WipeNotice.LinkUnfinished, erased.await())
            return Process(end = null).open()
        }
    }

    private fun listNaming(root: String, device: String): ByteArray {
        val rootBytes = root.toByteArray()
        val did = device.toByteArray()
        return ByteBuffer.allocate(4 + 1 + 4 + 2 + rootBytes.size + 1 + 2 + did.size + 32 + 64)
            .put("NYXD".toByteArray()).put(1).putInt(7).putShort(rootBytes.size.toShort()).put(rootBytes)
            .put(1).putShort(did.size.toShort()).put(did).array()
    }

    @Test
    fun `a join cut off at any step starts again from nothing, and only a finished one opens the chats`() = runBlocking {
        withTimeout(TIMEOUT_MS) {
            val first = Process(kill)
            first.scope.launch { first.runJoin() }
            first.ended.await()

            val restarted = Process(end = null)
            assertEquals(found, restarted.open())

            if (found == Found.HOME) {
                assertTrue(left.isEmpty())
                assertEquals(MAIN_LINK, restarted.book.ownDevices().single().linkPeerDid)
                assertEquals(2L, disk.count("conversations"))
                assertEquals("what came ahead of the account stands", PrivacyLevel.STANDARD, restarted.mainLevel.level)
                assertTrue(StoredHistoryArrival(preferences).owed)
                restarted.bringHistory()
                assertFalse(StoredHistoryArrival(preferences).owed)
                return@withTimeout
            }
            assertEquals("no chat of the account is left", 0L, disk.count("conversations"))
            if (found == Found.NEW_CODE) {
                assertNull("the next main device may tell another level", restarted.mainLevel.level)
                assertNull(disk.database.deviceDao().revOf(SyncOutbox.SETTINGS_SCOPE))
            }
            assertTrue("no old pair is left", restarted.book.ownDevices().none { it.linkPeerDid.isNotEmpty() })
            if (kill == Kill.CODE) {
                assertTrue(left.isEmpty())
            } else {
                while (left.isEmpty()) delay(POLL_MS)
                assertEquals("the main device is told over the pair that is over", listOf("did:peer:link-0"), left.toList())
            }

            vault = true
            val again = Process(end = null)
            again.runJoin()
            assertEquals("the next try finishes whole", Found.HOME, Process(end = null).open())
        }
    }

    companion object {
        private const val MAIN_LINK = "did:peer:main"
        private const val POLL_MS = 20L
        private const val TIMEOUT_MS = 30_000L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} -> {1}")
        fun table() = listOf(
            arrayOf(Kill.CODE, Found.WELCOME),
            arrayOf(Kill.PAIRED, Found.NEW_CODE),
            arrayOf(Kill.CHUNK, Found.NEW_CODE),
            arrayOf(Kill.BEFORE_ROWS, Found.WELCOME),
            arrayOf(Kill.ROWS_COMMITTED, Found.WELCOME),
            arrayOf(Kill.SETTINGS_WRITTEN, Found.WELCOME),
            arrayOf(Kill.FIRST_MINT, Found.WELCOME),
            arrayOf(Kill.KEYS_SENT, Found.WELCOME),
            arrayOf(Kill.LIST_FILED, Found.HOME),
            arrayOf(Kill.LISTED, Found.HOME),
            arrayOf(Kill.HISTORY, Found.HOME),
        )
    }
}
