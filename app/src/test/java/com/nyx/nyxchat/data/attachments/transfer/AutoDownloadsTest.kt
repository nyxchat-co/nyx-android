package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.data.attachments.AttachmentFileStore
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.data.wake.WakeState
import com.nyx.nyxchat.data.whistle.MailboxLinkDialer
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.MailboxRegistry
import com.nyx.nyxchat.data.whistle.RecordingDeliveries
import com.nyx.nyxchat.data.whistle.RecordingPow
import com.nyx.nyxchat.data.whistle.ScriptedSockets
import com.nyx.nyxchat.data.whistle.WhistlePacked
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.auth.LockDeadlineCheck
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.unpackedOf
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * The automatic downloads (`docs/protocols/attachments.md`, "On the device"): in this process, two
 * at a time, only in the foreground, only while the session is usable, paused when the network goes
 * and resumed on the next network or foregrounding; each item as the policy says, a tapped one left
 * to the download job; one held to unmetered networks stopped once the network is not, and moved
 * on the next unmetered one only. Nothing here ever dials.
 *
 * The downloads run in the test's background scope, which `advanceUntilIdle` leaves alone once only
 * background work is left, so each step is run with `runCurrent`; nothing here waits on virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class AutoDownloadsTest {

    private companion object {
        const val NOW = 20_000L * 86_400_000
        const val GROUP_ID = "group-1"
        const val WHISTLE_ID = "whistle-1"
        const val MAILBOX = "did:peer:2.mailbox"
    }

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var database: TestAppDatabase
    private lateinit var store: DownloadStore
    private lateinit var noBackupDir: File
    private val grants = FakeBlobGrants()
    private val downloads = FakeBlobDownloads()
    private val tapped = TappedDownloads()
    private val connections = MutableSharedFlow<Unit>()
    private var usable = true

    /** The chats on a mailbox at Maximum, and the mailboxes whose link is up. */
    private val onMailbox = mutableSetOf<String>()
    private val awaiting = mutableSetOf<String>()
    private val up = mutableSetOf<String>()
    private val authentications = MutableSharedFlow<String>()

    private val conditions = object : DownloadConditions {
        override val foreground = MutableStateFlow(true)
        override val network = MutableStateFlow(DownloadNetwork.UNMETERED)
    }

    private val sealed = sealObject(Random(7).nextBytes(100_000))

    @Before
    fun setUp() = runTest {
        // Room on the calling thread, so runCurrent runs the downloads in the background to their end
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        store = DownloadStore(database.attachmentDao(), database.messageDao(), database.conversationDao(), InlineTransactionRunner)
        noBackupDir = folder.newFolder("no_backup")
        database.conversationDao().insertConversation(testConversation())
        database.conversationDao().insertConversation(testConversation(id = GROUP_ID, type = ConversationType.GROUP))
        database.conversationDao().insertConversation(testConversation(id = WHISTLE_ID, type = ConversationType.WHISTLE))
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun TestScope.downloader() = ItemDownloader(
        store = store,
        grants = grants,
        downloads = downloads,
        files = AttachmentFileStore({ emptyList() }, StandardTestDispatcher(testScheduler), { noBackupDir }),
        session = { usable },
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun TestScope.autoDownloads(
        hold: MailboxHold = MailboxHold(linkUp = { it in up }) { it.startsWith(MAILBOX) },
        authentications: Flow<String> = this@AutoDownloadsTest.authentications,
    ) = AutoDownloads(
        session = { usable },
        store = dagger.Lazy { store },
        downloader = dagger.Lazy { downloader() },
        policy = testAutoDownloadPolicy { NOW },
        tapped = tapped,
        conditions = conditions,
        connections = connections,
        scope = backgroundScope,
        sleep = { },
        mailboxChats = object : MailboxChats {
            override suspend fun mailboxDidOf(conversationId: String): String? = mailboxOf(conversationId).takeIf { conversationId in onMailbox }

            override suspend fun awaitsMailbox(conversationId: String) = conversationId in awaiting
        },
        hold = hold,
        authentications = authentications,
        random = Random(1),
    )

    /** A received message [messageId] with one item of [kind] in [state], in [conversationId], of a blob of its own. */
    private suspend fun received(
        messageId: String,
        kind: String = "VOICE",
        conversationId: String = TEST_CONVERSATION_ID,
        state: TransferState = TransferState.REMOTE,
        localFile: String? = null,
    ): String {
        database.messageDao().insertMessage(testReceivedMessage(messageId, conversationId = conversationId))
        val itemId = "$messageId-item"
        val blobId = messageId.padEnd(22, 'A')
        database.attachmentDao().insertAttachments(listOf(testReceivedItem(itemId, messageId, state, sealed, kind = kind, blobId = blobId, localFile = localFile).copy(conversationId = conversationId)))
        return itemId
    }

    private fun mailboxOf(conversationId: String) = if (conversationId == TEST_CONVERSATION_ID) MAILBOX else "$MAILBOX-$conversationId"

    private suspend fun state(itemId: String) = database.attachmentDao().getAttachment(itemId)!!.transferState

    /** Queues a grant and a GET of the whole object for each of [count] downloads. */
    private fun answers(count: Int) = repeat(count) {
        grants.grantDownload(sealed.ciphertextSize)
        downloads.serve(sealed.bytes)
    }

    @Test
    fun `should download what the policy lets in, two at a time`() = runTest {
        // Given - three voice notes, each GET held until the gate opens
        val items = listOf("m1", "m2", "m3").map { received(it) }
        answers(3)
        val gate = CompletableDeferred<Unit>()
        var inFlight = 0
        var most = 0
        downloads.onGet = {
            inFlight++
            most = maxOf(most, inFlight)
            gate.await()
            inFlight--
        }
        val auto = autoDownloads()

        // When
        listOf("m1", "m2", "m3").forEach(auto::enqueue)
        runCurrent()

        // Then - two run, the third waits for a slot
        assertEquals(2, inFlight)
        assertEquals(2, downloads.offsets.size)

        // When
        gate.complete(Unit)
        runCurrent()

        // Then
        assertEquals(2, most)
        items.forEach { assertEquals(TransferState.AVAILABLE.name, state(it)) }
    }

    @Test
    fun `should leave to a tap what the policy does not download`() = runTest {
        // Given - a direct video and file, and an organisation's image in a whistle thread
        val video = received("video", kind = "VIDEO")
        val file = received("file", kind = "FILE")
        val whistle = received("org", kind = "IMAGE", conversationId = WHISTLE_ID)
        val auto = autoDownloads()

        // When
        listOf("video", "file", "org").forEach(auto::enqueue)
        runCurrent()

        // Then
        listOf(video, file, whistle).forEach { assertEquals(TransferState.REMOTE.name, state(it)) }
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should hold a group image for an unmetered network`() = runTest {
        // Given
        conditions.network.value = DownloadNetwork.METERED
        val image = received("image", kind = "IMAGE", conversationId = GROUP_ID)
        answers(1)
        val auto = autoDownloads()

        // When - on a metered network
        auto.enqueue("image")
        runCurrent()

        // Then
        assertEquals(TransferState.REMOTE.name, state(image))
        assertEquals(0, grants.downloadRequests.size)

        // When - on Wi-Fi
        conditions.network.value = DownloadNetwork.UNMETERED
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(image))
    }

    @Test
    fun `should stop a group image when Wi-Fi gives way to a metered network, and go on only on the next unmetered one`() = runTest {
        // Given - a group image downloading over Wi-Fi, its GET in flight after 70 000 bytes
        val image = received("image", kind = "IMAGE", conversationId = GROUP_ID)
        grants.grantDownload(sealed.ciphertextSize)
        val hang = CompletableDeferred<Unit>()
        var cancelled = false
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 70_000)
            try {
                hang.await()
            } finally {
                cancelled = true
            }
            BlobGetResult.Received(70_000)
        }
        val auto = autoDownloads()
        auto.enqueue("image")
        runCurrent()
        assertEquals(TransferState.DOWNLOADING.name, state(image))

        // When - the default network becomes cellular, with no gap
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - stopped, with what landed kept
        assertTrue(cancelled)
        assertEquals(TransferState.DOWNLOADING.name, state(image))
        assertEquals(70_000L, File(noBackupDir, "attachments/${database.attachmentDao().getAttachment(image)!!.localFile}.part").length())

        // When - through no network to cellular again, which starts a new round
        answers(1)
        conditions.network.value = DownloadNetwork.NONE
        runCurrent()
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - nothing fetched over cellular
        assertEquals(listOf(0L), downloads.offsets)
        assertEquals(TransferState.DOWNLOADING.name, state(image))

        // When - Wi-Fi again
        conditions.network.value = DownloadNetwork.UNMETERED
        runCurrent()

        // Then - the rest from where it stopped
        assertEquals(TransferState.AVAILABLE.name, state(image))
        assertEquals(listOf(0L, 70_000L), downloads.offsets)
    }

    @Test
    fun `should resume a group image a process that died left only on an unmetered network`() = runTest {
        // Given - DOWNLOADING with a part, on cellular
        conditions.network.value = DownloadNetwork.METERED
        val image = received("image", kind = "IMAGE", conversationId = GROUP_ID, state = TransferState.DOWNLOADING, localFile = "left.nyxb")
        File(noBackupDir, "attachments/left.nyxb.part").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(1_000))
        answers(1)
        val auto = autoDownloads()

        // When
        auto.resumeAfterPin()
        runCurrent()

        // Then
        assertEquals(0, grants.downloadRequests.size)
        assertEquals(TransferState.DOWNLOADING.name, state(image))

        // When
        conditions.network.value = DownloadNetwork.UNMETERED
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(image))
        assertEquals(listOf(1_000L), downloads.offsets)
    }

    @Test
    fun `should go on with a voice note when Wi-Fi gives way to a metered network`() = runTest {
        // Given - a voice note, which downloads on any network, its GET in flight
        val voice = received("voice")
        grants.grantDownload(sealed.ciphertextSize)
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        downloads.answers += { offset, sink ->
            try {
                gate.await()
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
            sink.write(sealed.bytes, offset.toInt(), sealed.bytes.size - offset.toInt())
            BlobGetResult.Received(sealed.bytes.size - offset)
        }
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()

        // When
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        // Then
        assertFalse(cancelled)
        assertEquals(TransferState.AVAILABLE.name, state(voice))
    }

    @Test
    fun `should start nothing in the background, and start on the next foregrounding`() = runTest {
        // Given - a descriptor stored over a socket still open in the background (decision B)
        conditions.foreground.value = false
        val voice = received("voice")
        answers(1)
        val auto = autoDownloads()

        // When
        auto.enqueue("voice")
        runCurrent()

        // Then
        assertEquals(TransferState.REMOTE.name, state(voice))
        assertEquals(0, grants.downloadRequests.size)

        // When
        conditions.foreground.value = true
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(voice))
    }

    @Test
    fun `should pause when the network goes and resume from the part when one is back`() = runTest {
        // Given - the first GET lands 70 000 bytes and then hangs
        val voice = received("voice")
        grants.grantDownload(sealed.ciphertextSize)
        val hang = CompletableDeferred<Unit>()
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 70_000)
            hang.await()
            BlobGetResult.Received(70_000)
        }
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()
        assertEquals(TransferState.DOWNLOADING.name, state(voice))

        // When - the network goes
        conditions.network.value = DownloadNetwork.NONE
        runCurrent()

        // Then - stopped with what landed kept, and nothing asked meanwhile
        assertEquals(TransferState.DOWNLOADING.name, state(voice))
        assertEquals(70_000L, File(noBackupDir, "attachments/${database.attachmentDao().getAttachment(voice)!!.localFile}.part").length())
        assertEquals(1, grants.downloadRequests.size)

        // When - a network is back
        answers(1)
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - a fresh grant, and the rest from where it stopped
        assertEquals(TransferState.AVAILABLE.name, state(voice))
        assertEquals(listOf(0L, 70_000L), downloads.offsets)
    }

    @Test
    fun `should pause when the app leaves the foreground`() = runTest {
        // Given - a GET in flight
        val voice = received("voice")
        grants.grantDownload(sealed.ciphertextSize)
        val hang = CompletableDeferred<Unit>()
        var cancelled = false
        downloads.answers += { _, _ ->
            try {
                hang.await()
            } finally {
                cancelled = true
            }
            BlobGetResult.Received(0)
        }
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()

        // When
        conditions.foreground.value = false
        runCurrent()

        // Then
        assertTrue(cancelled)
        assertEquals(TransferState.DOWNLOADING.name, state(voice))
    }

    @Test
    fun `should start nothing while the session is not usable, and start after the PIN`() = runTest {
        // Given
        usable = false
        val voice = received("voice")
        answers(1)
        val auto = autoDownloads()

        // When
        auto.enqueue("voice")
        runCurrent()

        // Then
        assertEquals(TransferState.REMOTE.name, state(voice))
        assertEquals(0, grants.downloadRequests.size)

        // When
        usable = true
        auto.resumeAfterPin()
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(voice))
    }

    @Test
    fun `should stop at the lock and start nothing again until the next PIN`() = runTest {
        // Given - a GET in flight
        val voice = received("voice")
        grants.grantDownload(sealed.ciphertextSize)
        val hang = CompletableDeferred<Unit>()
        downloads.answers += { _, _ ->
            hang.await()
            BlobGetResult.Received(0)
        }
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()

        // When - the lock deadline passes, while the app is still in the foreground
        auto.stop()
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - stopped, and nothing asked again
        assertEquals(TransferState.DOWNLOADING.name, state(voice))
        assertEquals(1, grants.downloadRequests.size)

        // When
        answers(1)
        auto.resumeAfterPin()
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(voice))
    }

    @Test
    fun `should resume after the PIN a download a process that died left`() = runTest {
        // Given - DOWNLOADING with a part, and nothing enqueued in this process
        val file = received("file", kind = "FILE", state = TransferState.DOWNLOADING, localFile = "left.nyxb")
        File(noBackupDir, "attachments/left.nyxb.part").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(1_000))
        answers(1)
        val auto = autoDownloads()

        // When
        auto.resumeAfterPin()
        runCurrent()

        // Then - resumed with no new decision, though a file never starts on its own: it was started before
        assertEquals(TransferState.AVAILABLE.name, state(file))
        assertEquals(listOf(1_000L), downloads.offsets)
    }

    @Test
    fun `should never resume on its own an organisation image a process that died left, handing it back to a tap`() = runTest {
        // Given - an organisation's image the source tapped, DOWNLOADING with a part, in a process that died
        val image = received("org", kind = "IMAGE", conversationId = WHISTLE_ID, state = TransferState.DOWNLOADING, localFile = "org.nyxb")
        File(noBackupDir, "attachments/org.nyxb.part").apply { parentFile!!.mkdirs() }.writeBytes(sealed.bytes.copyOf(1_000))
        answers(1)
        val auto = autoDownloads()

        // When - the next process's PIN
        auto.resumeAfterPin()
        runCurrent()

        // Then - no grant, no GET, and the item waits for another tap
        assertEquals(0, grants.downloadRequests.size)
        assertEquals(0, downloads.offsets.size)
        assertEquals(TransferState.REMOTE.name, state(image))
    }

    @Test
    fun `should choose no whistle item of a stored descriptor, in any state, on any network`() = runTest {
        // Given - an organisation's image waiting, and one left DOWNLOADING by a tap this process no longer knows of
        val waiting = received("org-1", kind = "IMAGE", conversationId = WHISTLE_ID)
        val started = received("org-2", kind = "IMAGE", conversationId = WHISTLE_ID, state = TransferState.DOWNLOADING)
        answers(2)
        val auto = autoDownloads()

        // When - on Wi-Fi, in the foreground, and on every network change after
        auto.enqueue("org-1")
        auto.enqueue("org-2")
        runCurrent()
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()
        conditions.network.value = DownloadNetwork.UNMETERED
        runCurrent()

        // Then
        assertEquals(0, grants.downloadRequests.size)
        assertEquals(TransferState.REMOTE.name, state(waiting))
        assertEquals(TransferState.DOWNLOADING.name, state(started))
    }

    @Test
    fun `should leave an item the user tapped to the download job`() = runTest {
        // Given
        val voice = received("voice", state = TransferState.DOWNLOADING)
        tapped.add(voice)
        val auto = autoDownloads()

        // When
        auto.enqueue("voice")
        auto.resumeAfterPin()
        runCurrent()

        // Then
        assertEquals(0, grants.downloadRequests.size)
    }

    @Test
    fun `should never dial, and ask again on the next connection`() = runTest {
        // Given - no socket: the grant is never sent
        val webSocketRepository: WebSocketRepository = mock()
        val connected = MutableStateFlow(false)
        whenever(webSocketRepository.isConnected).thenReturn(connected)
        val voice = received("voice")
        grants.failDownload(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
        val auto = AutoDownloads(
            session = { usable },
            store = dagger.Lazy { store },
            downloader = dagger.Lazy { downloader() },
            policy = testAutoDownloadPolicy { NOW },
            tapped = tapped,
            conditions = conditions,
            webSocketRepository = webSocketRepository,
            scope = backgroundScope,
            mailboxChats = NoMailboxChats,
            hold = MailboxHold.None,
            mailboxLinks = dagger.Lazy { mock<MailboxLinks> { on { authentications } doReturn MutableSharedFlow() } },
        )

        // When
        auto.enqueue("voice")
        runCurrent()

        // Then - it waits, and nothing opened a socket for it
        assertEquals(TransferState.DOWNLOADING.name, state(voice))
        assertEquals(1, grants.downloadRequests.size)
        verify(webSocketRepository, never()).connect()
        verify(webSocketRepository, never()).awaitConnected(any())

        // When - the app's own connection authenticates
        answers(1)
        connected.value = true
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(voice))
        verify(webSocketRepository, never()).connect()
    }

    @Test
    fun `should leave an item refused for good to a tap, deciding it no more`() = runTest {
        // Given - a daily limit on the mediator
        val voice = received("voice")
        grants.failDownload(BlobControlFailure.Refused(com.nyx.nyxchat.domain.websocket.model.NackCode.RATE_LIMITED, 3_600))
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()
        assertEquals(TransferState.REMOTE.name, state(voice))

        // When - something else wakes the downloads, and a network change too
        received("other", kind = "FILE")
        auto.enqueue("other")
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - asked once, and not again
        assertEquals(1, grants.downloadRequests.size)
        assertEquals(TransferState.REMOTE.name, state(voice))
    }

    @Test
    fun `should stop the download the user stops, keep its part, and leave the item to a tap`() = runTest {
        // Given - a voice note downloading, its GET hanging after 70 000 bytes
        val voice = received("voice")
        grants.grantDownload(sealed.ciphertextSize)
        val hang = CompletableDeferred<Unit>()
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 70_000)
            hang.await()
            BlobGetResult.Received(70_000)
        }
        val auto = autoDownloads()
        auto.enqueue("voice")
        runCurrent()
        assertEquals(TransferState.DOWNLOADING.name, state(voice))

        // When - the user stops it, and the transfer layer moves the row as it does
        auto.leaveToTap(voice)
        store.transition(voice, listOf(TransferState.DOWNLOADING), TransferState.REMOTE)
        runCurrent()

        // Then - the download ended with what landed kept, and nothing asked again
        assertEquals(TransferState.REMOTE.name, state(voice))
        assertEquals(70_000L, File(noBackupDir, "attachments/${database.attachmentDao().getAttachment(voice)!!.localFile}.part").length())
        assertEquals(1, grants.downloadRequests.size)

        // When - something else wakes the downloads, and a network change too
        received("other", kind = "FILE")
        auto.enqueue("other")
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()

        // Then - the voice note is a tap's now, decided no more
        assertEquals(1, grants.downloadRequests.size)
        assertEquals(TransferState.REMOTE.name, state(voice))
    }

    @Test
    fun `should hold to 50 automatic downloads from one sender a day`() = runTest {
        // Given - 51 voice notes from one contact
        val items = (1..51).map { received("v$it") }
        answers(50)
        val auto = autoDownloads()

        // When
        (1..51).forEach { auto.enqueue("v$it") }
        runCurrent()

        // Then - the 51st waits for a tap
        assertEquals(50, grants.downloadRequests.size)
        assertEquals(50, items.count { state(it) == TransferState.AVAILABLE.name })
        assertEquals(TransferState.REMOTE.name, state(items.last()))
    }

    @Test
    fun `should start what waits in a mailbox chat at its mailbox's authentication, and at no other event`() = runTest {
        // Given - a download a process that died left, in a chat on a mailbox whose link is up
        onMailbox += TEST_CONVERSATION_ID
        up += MAILBOX
        val item = received("left", state = TransferState.DOWNLOADING)
        answers(1)
        var asked: String? = null
        downloads.onGet = { asked = MailboxReach.current()?.mailbox }
        val auto = autoDownloads()
        auto.resumeAfterPin()
        runCurrent()

        // When - the main account connects, the network changes and the app is left and opened
        connections.emit(Unit)
        conditions.network.value = DownloadNetwork.METERED
        runCurrent()
        conditions.foreground.value = false
        runCurrent()
        conditions.foreground.value = true
        runCurrent()

        // Then
        assertEquals(0, grants.downloadRequests.size)

        // When
        authentications.emit(MAILBOX)
        runCurrent()

        // Then - asked, and under the reach of that mailbox alone, so that nothing is woken
        assertEquals(TransferState.AVAILABLE.name, state(item))
        assertEquals(MAILBOX, asked)
    }

    @Test
    fun `should ask nothing for a chat that waits for its mailbox, and download once the mailbox it got authenticates`() = runTest {
        awaiting += TEST_CONVERSATION_ID
        val item = received("early")
        answers(1)
        val auto = autoDownloads()

        auto.enqueue("early")
        connections.emit(Unit)
        runCurrent()

        assertEquals(TransferState.REMOTE.name, state(item))
        assertEquals(0, grants.downloadRequests.size)

        awaiting.clear()
        onMailbox += TEST_CONVERSATION_ID
        up += MAILBOX
        authentications.emit(MAILBOX)
        runCurrent()

        assertEquals(TransferState.AVAILABLE.name, state(item))
    }

    @Test
    fun `should look again at what a waiting chat kept back when told to`() = runTest {
        awaiting += TEST_CONVERSATION_ID
        val item = received("early")
        answers(1)
        val auto = autoDownloads()
        auto.enqueue("early")
        runCurrent()
        assertEquals(TransferState.REMOTE.name, state(item))

        // The level was lowered, and no connection or network says so
        awaiting.clear()
        auto.recheck()
        runCurrent()

        assertEquals(TransferState.AVAILABLE.name, state(item))
    }

    @Test
    fun `should download what just arrived on a mailbox, and ask nothing for it while the link is down`() = runTest {
        onMailbox += TEST_CONVERSATION_ID
        val item = received("arrived")
        answers(1)
        val auto = autoDownloads()

        auto.enqueue("arrived")
        runCurrent()

        assertEquals("nothing is asked and nothing is counted", TransferState.REMOTE.name, state(item))
        assertEquals(0, grants.downloadRequests.size)

        up += MAILBOX
        authentications.emit(MAILBOX)
        runCurrent()

        assertEquals(TransferState.AVAILABLE.name, state(item))
    }

    @Test
    fun `should go on with a mailbox download the background or another network cut, while its link stays up`() = runTest {
        // Given - a download under way in a mailbox chat
        onMailbox += TEST_CONVERSATION_ID
        up += MAILBOX
        val item = received("arrived")
        val hang = CompletableDeferred<Unit>()
        downloads.answers += { _, sink ->
            sink.write(sealed.bytes, 0, 70_000)
            hang.await()
            BlobGetResult.Received(70_000)
        }
        // For the download that goes on: its grant, and the GET after the one that hangs
        grants.grantDownload(sealed.ciphertextSize)
        answers(1)
        val auto = autoDownloads()
        auto.enqueue("arrived")
        runCurrent()
        assertEquals(TransferState.DOWNLOADING.name, state(item))

        // When - the app is left and opened: the link was kept, so it authenticates no more
        conditions.foreground.value = false
        runCurrent()
        conditions.foreground.value = true
        runCurrent()

        // Then
        assertEquals(TransferState.AVAILABLE.name, state(item))
    }

    @Test
    fun `should try a mailbox download again a while after its tries were spent, while its link stays up`() = runTest {
        onMailbox += TEST_CONVERSATION_ID
        up += MAILBOX
        val item = received("arrived")
        grants.failDownload(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))
        val auto = autoDownloads()
        auto.enqueue("arrived")
        runCurrent()
        assertEquals(TransferState.DOWNLOADING.name, state(item))

        // The wait is drawn between one minute and two
        answers(1)
        advanceTimeBy(59_000)
        runCurrent()
        assertEquals("not at once", 1, grants.downloadRequests.size)
        advanceTimeBy(61_001)
        runCurrent()

        assertEquals(TransferState.AVAILABLE.name, state(item))
    }

    @Test
    fun `should run one download at a time in each mailbox chat, each on its own link that is up`() = runTest {
        // Given - two voice notes in one mailbox chat and one in another, no GET answering
        onMailbox += TEST_CONVERSATION_ID
        onMailbox += GROUP_ID
        up += MAILBOX
        up += mailboxOf(GROUP_ID)
        received("first")
        received("second")
        received("other", conversationId = GROUP_ID)
        val hang = CompletableDeferred<Unit>()
        repeat(3) {
            grants.grantDownload(sealed.ciphertextSize)
            downloads.answers += { _, _ ->
                hang.await()
                BlobGetResult.Received(0)
            }
        }
        val auto = autoDownloads()

        auto.enqueue("first")
        auto.enqueue("second")
        auto.enqueue("other")
        runCurrent()

        assertEquals(listOf("first", "other"), grants.downloadRequests.map { it.first.trimEnd('A') })
    }

    @Test
    fun `should never dial for a mailbox download, which the sweep brings when the link does not come up by itself`() = runTest {
        // Given - over the real links: one download a process that died left, one message that has just arrived, no link up
        onMailbox += TEST_CONVERSATION_ID
        database.mailboxDao().insert(MailboxEntity(did = MAILBOX, conversation = TEST_CONVERSATION_ID, wakeKey = "key", state = "ACTIVE"))
        val started = received("started", state = TransferState.DOWNLOADING)
        val arrived = received("arrived")
        answers(2)
        val sockets = ScriptedSockets()
        val navia: NaviaManager = mock()
        val tor: TorController = mock()
        whenever(tor.status).thenReturn(MutableStateFlow<TorStatus>(TorStatus.Ready))
        val registry = MailboxRegistry(navia, dagger.Lazy { database.mailboxDao() })
        val links = mailboxLinks(sockets, navia, tor, registry)
        val auto = autoDownloads(hold = MailboxHold(linkUp = links::isUp) { it == MAILBOX }, authentications = links.authentications)

        // When - an hour with nothing that brings the link up
        auto.resumeAfterPin()
        auto.enqueue("arrived")
        advanceTimeBy(60 * 60_000L)

        // Then - nothing was dialled for either
        assertEquals(emptyList<String>(), sockets.dids)
        assertEquals(0, grants.downloadRequests.size)

        // When - the sweep, which finds the mailbox owing and dials it
        val dialer = MailboxLinkDialer(links, registry, StorageClock { NOW }, mock { on { read() } doReturn WakeState() }, HeldDownloads(testAutoDownloadPolicy { NOW }, conditions, tapped))
        assertTrue("nothing is owed for the download that was started", dialer.mailboxes().single { it.did == MAILBOX }.owes)
        backgroundScope.launch { dialer.dial(MAILBOX) }
        advanceTimeBy(10_000)

        // Then - both came over the link the sweep brought up
        assertEquals(TransferState.AVAILABLE.name to TransferState.AVAILABLE.name, state(started) to state(arrived))
        assertEquals(1, sockets.dids.size)
        assertFalse("still owed", dialer.mailboxes().single { it.did == MAILBOX }.owes)
    }

    /** The mailbox links as the app wires them, with a mediator that authenticates each socket a second after it opens. */
    private suspend fun TestScope.mailboxLinks(sockets: ScriptedSockets, navia: NaviaManager, tor: TorController, registry: MailboxRegistry): MailboxLinks {
        var authId = ""
        doAnswer {
            authId = JSONObject(it.getArgument<String>(0)).getString("id")
            WhistlePacked(it.getArgument(1), it.getArgument(0), null)
        }.whenever(navia).packWhistleDirectIfOpen(any(), any(), any())
        backgroundScope.launch {
            while (sockets.sockets.isEmpty()) delay(100)
            val socket = sockets.sockets.first()
            val listener = sockets.listeners.first()
            delay(1_000)
            val hello = JSONObject()
                .put("type", "https://didcomm.org/navia/1.0/hello")
                .put("challenge", Base64Url.encode(ByteArray(16) { (it + 1).toByte() }))
                .put("pow", JSONObject().put("alg", "sha256").put("bits_known", 8).put("bits_new", 20))
            listener.onMessage(socket, hello.toString())
            delay(100)
            val ack = "{\"protected\":\"eyJ\",\"ciphertext\":\"ACK\"}"
            val body = JSONObject().put("ids", JSONArray(listOf(authId))).put("session", JSONObject().put("nonce", "nonce").put("features", JSONArray(listOf("blob/1"))))
            whenever(navia.unpackIfOpen(ack)).thenReturn(
                unpackedOf(id = "mediator-auth", msgType = "https://didcomm.org/navia/1.0/ack", body = body.toString(), from = BuildConfig.FIXED_MEDIATOR_DID, to = listOf(MAILBOX)),
            )
            listener.onMessage(socket, ack)
        }
        val visibility = object : AppVisibility {
            override fun isVisible(): Boolean = true
            override val starts: Flow<Unit> = MutableSharedFlow()
            override val stops: Flow<Unit> = MutableSharedFlow()
        }
        return MailboxLinks(
            tor = tor,
            bridges = TorBridgeStore(InMemoryAutoDownloadPreferences()),
            sockets = sockets,
            pow = RecordingPow(),
            navia = navia,
            deliveries = RecordingDeliveries(),
            visibility = visibility,
            registry = registry,
            attributes = dagger.Lazy { mock() },
            receipts = dagger.Lazy { DeliveredReceiptQueue.None },
            lockDeadline = dagger.Lazy { LockDeadlineCheck { false } },
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            random = Random(7),
            maximum = { true },
        ).also { it.onSessionOpen() }
    }
}
