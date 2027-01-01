package com.nyx.nyxchat.domain.devices

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.InlineTransactionRunner
import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.OutboxSyncQueue
import com.nyx.nyxchat.data.devices.RoomDeviceBook
import com.nyx.nyxchat.data.devices.toDomain
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.sync.RecordingStore
import com.nyx.nyxchat.data.sync.RecordingWire
import com.nyx.nyxchat.data.sync.SyncOutbox
import com.nyx.nyxchat.domain.control.ControlWire
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.invite.usecase.RequestWithQrUseCase
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** What a linked device asks of its main device, and what the main device answers (protocol 7.7, `ask` and `answer`). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RootRequestsTest {

    private lateinit var database: TestAppDatabase
    private lateinit var requests: RootRequests
    private val wire = RecordingWire()
    private val taken = mutableListOf<String>()
    private val invited = mutableListOf<Pair<String, List<String>>>()
    private val created = mutableListOf<List<String>>()
    private var shown = 0
    private var packed = 0
    private var making: CompletableDeferred<Unit>? = null
    private val announced = mutableListOf<String>()
    private var owed = emptyList<String>()
    private var sending: CompletableDeferred<Unit>? = null
    private val accepted = mutableListOf<Triple<String, String?, String?>>()
    private var maximum = false
    private var onMailbox = false
    private var elapsedMs = 0L
    private var told: PrivacyLevel? = null
    private val mainLevel = object : MainDeviceLevel {
        override val level get() = told

        override fun remember(level: PrivacyLevel, rev: Long): Boolean {
            told = level
            return true
        }

        override fun raisedHere(level: PrivacyLevel, rev: Long) = Unit

        override fun forget() = Unit
    }
    private var takeResult: RequestWithQrUseCase.Outcome = RequestWithQrUseCase.Outcome.Sent("conv-1")

    private val ops = object : RootOps {
        override suspend fun showCode(): String? {
            shown++
            return "code"
        }

        override suspend fun takeCode(code: String): RequestWithQrUseCase.Outcome {
            taken += code
            return takeResult
        }

        override suspend fun createGroup(name: String, members: List<String>): String? {
            making?.await()
            created += members
            return "group-1"
        }

        override suspend fun inviteToGroup(groupId: String, members: List<String>): Boolean {
            invited += groupId to members
            return true
        }

        override suspend fun acceptGroup(inviteId: String, groupId: String?, inviterDid: String?): Boolean {
            accepted += Triple(inviteId, groupId, inviterDid)
            return true
        }

        override suspend fun history(): String {
            packed++
            return "transfer-qr"
        }

        override suspend fun staysOffMain(conversationId: String): Boolean = onMailbox

        override suspend fun announce(conversationId: String): List<String> {
            announced += conversationId
            sending?.await()
            return owed
        }
    }

    private val arrival = FakeHistoryArrival()
    private val lateChats = mutableListOf<String>()
    private val linkedDevice = OwnDeviceEntity("d-linked", "Tablet", "android", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2")
    private val mainDevice = OwnDeviceEntity("d-main", "Phone", "android", main = true, linkOurDid = "did:peer:l3", linkPeerDid = "did:peer:l4")

    @Before
    fun setUp() {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        requests = startedRequests()
    }

    /** The asks of a process that has just started. */
    private fun startedRequests(over: ControlWire = wire): RootRequests {
        val queue = OutboxSyncQueue(SyncOutbox(database.deviceDao(), DeviceDirectory(database.deviceDao()), RecordingStore(), over) { 1L })
        return RootRequests(RoomDeviceBook(database.deviceDao(), InlineTransactionRunner), queue, ops, maximumMode { maximum }, mainLevel, arrival, CoroutineScope(Dispatchers.Unconfined), dagger.Lazy { LateAnnouncements { chat, _ -> lateChats += chat } }) { elapsedMs }
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** This install is a linked device: its own-device row names the main device. */
    private suspend fun asLinked() = database.deviceDao().putOwnDevice(mainDevice)

    /** This install is the main device: its own-device row names a linked one. */
    private suspend fun asMain() = database.deviceDao().putOwnDevice(linkedDevice)

    private fun askOf(code: String, id: String = "a1") = Ask(id, LinkItems.OP_TAKE_CODE, JSONObject().put("code", code))

    private fun sentAnswer(): Answer = LinkItems.parseAnswer(wire.sent.last().items.single() as SyncItem.Other)!!

    /** The two apps write and read the same `announce` ask and answers. */
    private val announce = JSONObject(checkNotNull(javaClass.getResourceAsStream("/announce_v1.json")).use { String(it.readBytes(), Charsets.UTF_8) })

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is Number -> value.toLong()
        else -> value
    }

    @Test
    fun `a linked device writes the announce ask of the fixture`() = runTest {
        asLinked()
        val expected = announce.getJSONObject("ask")

        requests.askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", expected.getJSONObject("args").getString("conv")), timeoutMs = 100, nowMs = expected.getJSONObject("args").getLong("at"))

        val written = JSONObject((wire.sent.single().items.single() as SyncItem.Other).json)
        assertEquals(plain(expected), plain(written.put("id", expected.getString("id"))))
    }

    /** The ask of the fixture as the main device takes it at [atMs], and its answers so far. */
    private suspend fun announceAt(atMs: Long = announce.getJSONObject("ask").getJSONObject("args").getLong("at"), id: String? = null) {
        val ask = JSONObject(announce.getJSONObject("ask").toString()).apply { if (id != null) put("id", id) }
        requests.take(linkedDevice.toDomain(), checkNotNull(LinkItems.parseAsk(SyncItem.Other("ask", ask.toString()))), atMs)
    }

    private fun answers() = wire.sent.map { JSONObject((it.items.single() as SyncItem.Other).json) }

    @Test
    fun `announce sends the lists of the chat and names who is still owed, and a stale one, one at Maximum or for a chat on a mailbox sends none`() = runTest {
        asMain()
        val at = announce.getJSONObject("ask").getJSONObject("args").getLong("at")
        val conversation = announce.getJSONObject("ask").getJSONObject("args").getString("conv")
        val stillOwed = announce.getJSONObject("owed").getJSONObject("result").getJSONArray("owed")
        // The answer of the fixture, whether the level is Maximum or the chat is on a mailbox, who stays owed, when it is taken, whether the lists are sent
        for (case in listOf(
            Announced("done", false, false, at, true),
            Announced("owed", false, true, at + 10 * 60_000L, true),
            Announced("stale", false, false, at + 10 * 60_000L + 1, false),
            Announced("main_only", true, false, at, false),
            Announced("main_only", false, false, at, false, mailbox = true),
        )) {
            announced.clear()
            wire.sent.clear()
            maximum = case.maximum
            onMailbox = case.mailbox
            owed = if (case.stays) List(stillOwed.length()) { stillOwed.getString(it) } else emptyList()

            announceAt(case.takenAt)
            runCurrent()

            assertEquals(case.answer, plain(announce.getJSONObject(case.answer)), plain(answers().single()))
            assertEquals(case.answer, if (case.sends) listOf(conversation) else emptyList<String>(), announced)
        }
    }

    private data class Announced(val answer: String, val maximum: Boolean, val stays: Boolean, val takenAt: Long, val sends: Boolean, val mailbox: Boolean = false)

    @Test
    fun `an announce does not hold up what else arrives, runs one at a time for a chat and ends at a lock`() = runTest {
        asMain()
        sending = CompletableDeferred()

        announceAt(id = "a1")
        announceAt(id = "a2")
        runCurrent()
        assertEquals("the second waits for the first", 1, announced.size)
        assertTrue(answers().isEmpty())
        sending!!.complete(Unit)
        runCurrent()
        assertEquals(listOf("a1", "a2"), answers().map { it.getString("id") })

        sending = CompletableDeferred()
        wire.sent.clear()
        announceAt(id = "a3")
        runCurrent()
        requests.onLocked()
        sending!!.complete(Unit)
        runCurrent()
        assertTrue(answers().isEmpty())
    }

    @Test
    fun `an unanswered announce of one chat is not forgotten for an ask of another, and a lock forgets it`() = runTest {
        asLinked()
        val late = mutableListOf<String>()
        suspend fun announce(chat: String, atMs: Long) = requests.askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", chat), timeoutMs = 100, nowMs = atMs) { late += chat }
        fun asks() = wire.sent.map { LinkItems.parseAsk(it.items.single() as SyncItem.Other)!! }

        announce("c1", 0)
        announce("c2", 11 * 60_000L)
        requests.onAnswer(Answer(asks().first().id, true, JSONObject()))
        assertEquals(listOf("c1"), late)

        // Answered, so the next of it is a new ask; and one of before a lock is nobody's
        announce("c1", 12 * 60_000L)
        assertEquals(3, asks().size)
        requests.onLocked()
        announce("c2", 12 * 60_000L)
        requests.onAnswer(Answer(asks()[1].id, true, JSONObject()))
        assertEquals(4, asks().size)
        assertEquals(listOf("c1"), late)
    }

    @Test
    fun `a stale answer says whether the ask had lain long, and the next ask is written by the time it told`() = runTest {
        asLinked()
        val told = mutableListOf<Boolean>()
        suspend fun announce(chat: String) = requests.askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", chat), timeoutMs = 100, nowMs = 5_000) { told += (it as RootRequests.Reply.Failed).old }
        fun asks() = wire.sent.map { LinkItems.parseAsk(it.items.single() as SyncItem.Other)!! }
        val ahead = 3 * 60 * 60_000L

        for ((chat, lay) in listOf("c1" to 10 * 60_000L + 1, "c2" to 10 * 60_000L)) {
            announce(chat)
            elapsedMs += lay
            requests.onAnswer(Answer(asks().last().id, false, JSONObject().put("error", RootRequests.ERROR_STALE).put("now", System.currentTimeMillis() + ahead)))
        }
        announce("c3")

        assertEquals(listOf(true, false), told)
        assertEquals(5_000 + ahead.toDouble(), asks().last().args.getLong("at").toDouble(), 60_000.0)
    }

    @Test
    fun `only a young ask that is still waited for tells the time of the main device`() = runTest {
        asLinked()
        suspend fun announce(chat: String) = requests.askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", chat), timeoutMs = 100, nowMs = 5_000)
        fun asks() = wire.sent.map { LinkItems.parseAsk(it.items.single() as SyncItem.Other)!! }
        fun stale(id: String) = requests.onAnswer(Answer(id, false, JSONObject().put("error", RootRequests.ERROR_STALE).put("now", System.currentTimeMillis() + 3 * 60 * 60_000L)), fromMain = true)

        announce("c1")
        elapsedMs += 10 * 60_000L + 1
        stale(asks().last().id)
        stale("an-ask-nobody-waits-for")
        announce("c2")

        assertEquals(5_000L, asks().last().args.getLong("at"))
    }

    @Test
    fun `an answer nobody waits for is an announcement only where it names an announced chat`() = runTest {
        asLinked()

        // A code the main device took names its chat too, and its ask can be of a process before this one
        requests.onAnswer(Answer("a-take-of-before", true, JSONObject().put("conv", "conv-1")), fromMain = true)
        assertTrue(lateChats.isEmpty())
        requests.onAnswer(Answer("an-announce-of-before", true, JSONObject().put("announced", "conv-2")), fromMain = true)
        assertEquals(listOf("conv-2"), lateChats)
    }

    @Test
    fun `an announce that waited its turn while its asker was removed is not served`() = runTest {
        asMain()
        sending = CompletableDeferred()
        announceAt(id = "a1")
        announceAt(id = "a2")
        runCurrent()

        database.deviceDao().deleteOwnDevice(linkedDevice.toDomain().id)
        sending!!.complete(Unit)
        runCurrent()

        assertEquals(1, announced.size)
    }

    @Test
    fun `an answer that comes after the wait of an ask that is made once is still told`() = runTest {
        asLinked()
        val late = mutableListOf<RootRequests.Reply>()

        assertEquals(RootRequests.Reply.TimedOut, requests.askOnce(LinkItems.OP_ANNOUNCE, JSONObject().put("conv", "c1"), timeoutMs = 100) { late += it })
        assertTrue(late.isEmpty())
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!
        requests.onAnswer(Answer(ask.id, true, JSONObject()))

        assertTrue(late.single() is RootRequests.Reply.Done)
    }

    @Test
    fun `an ask goes to the main device and its answer ends the wait`() = runTest {
        asLinked()

        val reply = async { requests.ask(LinkItems.OP_SHOW_CODE) }
        runCurrent()
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!
        requests.onAnswer(Answer(ask.id, true, JSONObject().put("code", "abc")))

        assertEquals("abc", (reply.await() as RootRequests.Reply.Done).result.getString("code"))
    }

    @Test
    fun `an ask the main device never answers times out, and a late answer changes nothing`() = runTest {
        asLinked()

        val reply = requests.ask(LinkItems.OP_SHOW_CODE, timeoutMs = 100)
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!
        requests.onAnswer(Answer(ask.id, true, JSONObject()))

        assertEquals(RootRequests.Reply.TimedOut, reply)
    }

    @Test
    fun `the same thing asked again waits for the first ask while the main device can still serve it`() = runTest {
        asLinked()
        fun args() = JSONObject().put("name", "Friends")
        fun asks() = wire.sent.map { LinkItems.parseAsk(it.items.single() as SyncItem.Other)!! }

        assertEquals(RootRequests.Reply.TimedOut, requests.askOnce(LinkItems.OP_CREATE_GROUP, args(), timeoutMs = 100, nowMs = 1_000))
        assertEquals(1_000L, asks().single().args.getLong("at"))
        requests.onAnswer(Answer(asks().single().id, true, JSONObject().put("group_id", "g1")))
        val again = requests.askOnce(LinkItems.OP_CREATE_GROUP, args(), timeoutMs = 100, nowMs = 2_000)
        assertEquals("g1", (again as RootRequests.Reply.Done).result.getString("group_id"))
        assertEquals(1, asks().size)

        // Answered, so this is a new wish; and so is one whose ask has grown too old
        requests.askOnce(LinkItems.OP_CREATE_GROUP, args(), timeoutMs = 100, nowMs = 3_000)
        requests.askOnce(LinkItems.OP_CREATE_GROUP, args(), timeoutMs = 100, nowMs = 3_000 + 10 * 60_000L + 1)
        assertEquals(3, asks().size)
    }

    @Test
    fun `a main device that answers it could not is reported with its error`() = runTest {
        asLinked()

        val reply = async { requests.ask(LinkItems.OP_TAKE_CODE, JSONObject().put("code", "x")) }
        runCurrent()
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!
        requests.onAnswer(Answer(ask.id, false, JSONObject().put("error", RootRequests.ERROR_UNSUPPORTED)))

        assertEquals(RootRequests.ERROR_UNSUPPORTED, (reply.await() as RootRequests.Reply.Failed).error)
    }

    @Test
    fun `a device with no main device has nobody to ask and sends nothing`() = runTest {
        assertEquals(RootRequests.Reply.NoMainDevice, requests.ask(LinkItems.OP_SHOW_CODE))

        assertTrue(wire.sent.isEmpty())
    }

    @Test
    fun `the main device sends the group invites a linked device just asked for, and answers an old or a future request as stale`() = runTest {
        asMain()
        val now = 100 * 60_000L
        fun askAt(at: Long?) = Ask("a-$at", LinkItems.OP_INVITE_GROUP, JSONObject().put("group_id", "g1").put("members", JSONArray().put("did:peer:ana")).put("at", at))

        for (at in listOf(now - 10 * 60_000L, now + 10 * 60_000L)) {
            requests.take(linkedDevice.toDomain(), askAt(at), now)
            assertTrue(sentAnswer().ok)
        }
        invited.clear()
        for (at in listOf(now - 10 * 60_000L - 1, now + 10 * 60_000L + 1, null)) {
            requests.take(linkedDevice.toDomain(), askAt(at), now)
            assertEquals(RootRequests.ERROR_STALE, sentAnswer().result.getString("error"))
        }

        assertTrue(invited.isEmpty())
    }

    /** Every ask that has the main device make something under a root, each as one that would be served below Maximum. */
    private fun rootAsks() = listOf(
        LinkItems.OP_SHOW_CODE to JSONObject(),
        LinkItems.OP_TAKE_CODE to JSONObject().put("code", "one two three"),
        LinkItems.OP_CREATE_GROUP to JSONObject().put("name", "Friends"),
        LinkItems.OP_ACCEPT_GROUP to JSONObject().put("group_id", "g1"),
        LinkItems.OP_INVITE_GROUP to JSONObject().put("group_id", "g1").put("members", JSONArray().put("did:peer:ana")).put("at", 0),
    )

    @Test
    fun `a main device at Maximum does nothing a linked one asks of its roots, and says so at once`() = runTest {
        asMain()
        maximum = true

        for ((op, args) in rootAsks()) {
            requests.take(linkedDevice.toDomain(), Ask("a-$op", op, args), 0)
            assertEquals(op, RootRequests.ERROR_MAIN_ONLY, sentAnswer().result.getString("error"))
        }

        assertEquals(0, shown)
        assertTrue(taken.isEmpty() && created.isEmpty() && accepted.isEmpty() && invited.isEmpty())
    }

    @Test
    fun `a linked device asks by the level of its main device, not by its own`() = runTest {
        asLinked()
        // Its own level at Maximum, what the main device told of its own, and whether the asks go. The last two are the main device's coming down
        val cases = listOf(
            Triple(true, null, true),
            Triple(true, PrivacyLevel.STANDARD, true),
            Triple(false, PrivacyLevel.MAXIMUM, false),
            Triple(true, PrivacyLevel.TOR, true),
        )
        for ((own, level, goes) in cases) {
            maximum = own
            told = level
            val before = wire.sent.size
            for ((op, args) in rootAsks()) {
                for (reply in listOf(requests.ask(op, args, timeoutMs = 100), requests.askOnce(op, args, timeoutMs = 100))) {
                    val expected = if (goes) "sent" else RootRequests.ERROR_MAIN_ONLY
                    assertEquals("$op at $own/$level", expected, (reply as? RootRequests.Reply.Failed)?.error ?: "sent")
                }
            }
            assertEquals("$own/$level", goes, wire.sent.size > before)
        }
    }

    @Test
    fun `at Maximum the history is asked for at once only where the person waits for it, and an ask that lay here goes then`() = runTest {
        asLinked()
        maximum = true
        told = PrivacyLevel.MAXIMUM

        assertTrue(requests.askForHistory(byPerson = false))
        assertTrue(wire.sent.isEmpty())
        requests.hurryHistory()

        assertEquals(LinkItems.OP_HISTORY, LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!.op)
    }

    @Test
    fun `the code for the history is taken whenever it comes, from an ask before a restart too, and spares another ask`() = runTest {
        asLinked()
        requests.askForHistory(byPerson = false)
        assertEquals(RootRequests.Reply.TimedOut, requests.historyAnswer(100))

        requests.onAnswer(Answer("asked-before-the-restart", ok = true, result = JSONObject().put("qr", "the-qr")))
        elapsedMs = 5_000
        requests.askForHistory(byPerson = false)

        val answer = requests.historyAnswer(100) as RootRequests.Reply.Done
        assertEquals("the-qr" to 0L, answer.result.getString("qr") to answer.atMs)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `a code nobody waited for ends its ask, so the next run of the app asks for another`() = runTest {
        asLinked()
        requests.askForHistory(byPerson = false)
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!

        requests.onAnswer(Answer(ask.id, ok = true, result = JSONObject().put("qr", "the-qr")))

        assertNull(arrival.ask)
        assertTrue(requests.historyAnswer(100) is RootRequests.Reply.Done)
    }

    @Test
    fun `a refusal of the history counts for the ask that is out, after a restart too, and for no other`() = runTest {
        asLinked()
        requests.askForHistory(byPerson = false)
        val ask = LinkItems.parseAsk(wire.sent.single().items.single() as SyncItem.Other)!!
        val refusal = JSONObject().put("error", RootRequests.ERROR_FAILED)
        requests = startedRequests()

        requests.onAnswer(Answer("an-older-ask", ok = false, result = refusal))
        assertEquals(RootRequests.Reply.TimedOut, requests.historyAnswer(100))

        requests.onAnswer(Answer(ask.id, ok = false, result = refusal))
        assertTrue(requests.historyAnswer(100) is RootRequests.Reply.Failed)
    }

    @Test
    fun `a refusal that is here before the ask is acknowledged ends the wait too`() = runTest {
        asLinked()
        val quick = object : ControlWire {
            override suspend fun send(envelope: String, from: String, to: String, dial: Boolean): WireResult {
                val ask = LinkItems.parseAsk(SyncWire.parse(JSONObject(envelope).get("body")).single() as SyncItem.Other)!!
                requests.onAnswer(Answer(ask.id, ok = false, result = JSONObject().put("error", RootRequests.ERROR_FAILED)))
                return WireResult.ACKED
            }
        }
        requests = startedRequests(quick)

        requests.askForHistory(byPerson = true)

        assertTrue(requests.historyAnswer(100) is RootRequests.Reply.Failed)
    }

    @Test
    fun `a main device makes the group with the contacts a linked one names`() = runTest {
        asMain()

        requests.take(linkedDevice.toDomain(), Ask("a1", LinkItems.OP_CREATE_GROUP, JSONObject().put("name", "Friends").put("members", JSONArray().put("did:peer:ana"))))

        assertEquals(listOf(listOf("did:peer:ana")), created)
        assertTrue(sentAnswer().ok)
    }

    @Test
    fun `an ask that comes again is answered as before, and nothing is made twice`() = runTest {
        asMain()
        val ask = Ask("a1", LinkItems.OP_CREATE_GROUP, JSONObject().put("name", "Friends").put("members", JSONArray()))

        requests.take(linkedDevice.toDomain(), ask)
        requests.take(linkedDevice.toDomain(), ask)

        assertEquals(1, created.size)
        val answers = wire.sent.map { LinkItems.parseAnswer(it.items.single() as SyncItem.Other)!! }
        assertEquals(listOf("a1" to true, "a1" to true), answers.map { it.id to it.ok })
        assertEquals("group-1", answers.first().result.getString("group_id"))
    }

    @Test
    fun `what is kept of an answer is how it ended, and nothing it named`() = runTest {
        asMain()
        val asks = listOf(
            askOf("qr", id = "a-take"),
            Ask("a-make", LinkItems.OP_CREATE_GROUP, JSONObject().put("name", "Friends").put("members", JSONArray())),
        )
        val refused = askOf("", id = "a-empty")

        (asks + refused).forEach { ask ->
            requests.take(linkedDevice.toDomain(), ask)
            requests.take(linkedDevice.toDomain(), ask)
        }

        val again = wire.sent.chunked(2).map { LinkItems.parseAnswer(it.last().items.single() as SyncItem.Other)!! }
        assertEquals(listOf("a-take" to true, "a-make" to true, "a-empty" to false), again.map { it.id to it.ok })
        assertEquals(listOf("{}", "{}", JSONObject().put("error", RootRequests.ERROR_FAILED).toString()), again.map { it.result.toString() })
        assertEquals(listOf("qr"), taken)
    }

    @Test
    fun `an ask for a code or for the history runs each time, and its secret is not kept`() = runTest {
        asMain()

        listOf(LinkItems.OP_SHOW_CODE, LinkItems.OP_HISTORY).forEach { op ->
            val ask = Ask("a-$op", op, JSONObject())
            requests.take(linkedDevice.toDomain(), ask)
            requests.take(linkedDevice.toDomain(), ask)
        }

        assertEquals(2, shown)
        assertEquals(2, packed)
        assertTrue(wire.sent.all { LinkItems.parseAnswer(it.items.single() as SyncItem.Other)!!.ok })
    }

    @Test
    fun `an ask that is still worked on is not run beside itself`() = runTest {
        asMain()
        val held = CompletableDeferred<Unit>()
        making = held
        val ask = Ask("a1", LinkItems.OP_CREATE_GROUP, JSONObject().put("name", "Friends").put("members", JSONArray()))
        val first = launch(start = CoroutineStart.UNDISPATCHED) { requests.take(linkedDevice.toDomain(), ask) }

        requests.take(linkedDevice.toDomain(), ask)
        assertTrue(wire.sent.isEmpty())
        held.complete(Unit)
        first.join()

        assertEquals(1, created.size)
        assertEquals(1, wire.sent.size)
    }

    @Test
    fun `a group asked for too long ago is not made, and one from a 1_0 device that names no time is`() = runTest {
        asMain()
        val now = 100 * 60_000L
        fun ask() = JSONObject().put("name", "Friends").put("members", JSONArray())

        requests.take(linkedDevice.toDomain(), Ask("a1", LinkItems.OP_CREATE_GROUP, ask().put("at", now - 10 * 60_000L - 1)), now)
        assertEquals(RootRequests.ERROR_STALE, sentAnswer().result.getString("error"))
        assertTrue(created.isEmpty())

        requests.take(linkedDevice.toDomain(), Ask("a2", LinkItems.OP_CREATE_GROUP, ask().put("at", now)), now)
        requests.take(linkedDevice.toDomain(), Ask("a3", LinkItems.OP_CREATE_GROUP, ask()), now)
        assertEquals(2, created.size)
    }

    @Test
    fun `an accept reaches the main device with what names the invite there, and one from a 1_0 device with its row id alone`() = runTest {
        asMain()

        requests.take(linkedDevice.toDomain(), Ask("a1", LinkItems.OP_ACCEPT_GROUP, JSONObject().put("group_id", "row").put("group", "g1").put("inviter", "did:peer:ana")))
        requests.take(linkedDevice.toDomain(), Ask("a2", LinkItems.OP_ACCEPT_GROUP, JSONObject().put("group_id", "row")))

        assertEquals(listOf(Triple("row", "g1", "did:peer:ana"), Triple("row", null, null)), accepted)
    }

    @Test
    fun `the main device takes the code of a linked device with its existing use case and answers with the chat`() = runTest {
        asMain()

        requests.take(linkedDevice.toDomain(), askOf("one two three"))

        assertEquals(listOf("one two three"), taken)
        val answer = sentAnswer()
        assertEquals("a1", answer.id)
        assertTrue(answer.ok)
        assertEquals("conv-1", answer.result.getString("conv"))
    }

    @Test
    fun `a code the main device could not take is answered as failed, not left to time out`() = runTest {
        asMain()
        takeResult = RequestWithQrUseCase.Outcome.Failed

        requests.take(linkedDevice.toDomain(), askOf("one two three"))

        val answer = sentAnswer()
        assertFalse(answer.ok)
        assertEquals(RootRequests.ERROR_FAILED, answer.result.getString("error"))
    }

    @Test
    fun `a take-code with no code is refused without running the use case`() = runTest {
        asMain()

        requests.take(linkedDevice.toDomain(), Ask("a2", LinkItems.OP_TAKE_CODE, JSONObject()))

        assertTrue(taken.isEmpty())
        assertFalse(sentAnswer().ok)
    }

    @Test
    fun `a take-code that was refused is answered with the reason the person can read`() = runTest {
        asMain()
        val cases = mapOf(
            RequestWithQrUseCase.Outcome.Invalid to RootRequests.ERROR_INVALID,
            RequestWithQrUseCase.Outcome.Known to RootRequests.ERROR_KNOWN,
            RequestWithQrUseCase.Outcome.Failed to RootRequests.ERROR_FAILED,
        )
        for ((outcome, error) in cases) {
            takeResult = outcome
            requests.take(linkedDevice.toDomain(), askOf("{\"did\":1}", id = error))
            val answer = sentAnswer()
            assertFalse(answer.ok)
            assertEquals(error, answer.result.getString("error"))
        }
    }

    @Test
    fun `an operation the main device does not know is answered as unsupported`() = runTest {
        asMain()

        requests.take(linkedDevice.toDomain(), Ask("a3", "make-coffee", JSONObject()))

        assertEquals(RootRequests.ERROR_UNSUPPORTED, sentAnswer().result.getString("error"))
    }

    @Test
    fun `a linked device does not answer an ask`() = runTest {
        asLinked()

        requests.take(mainDevice.toDomain(), askOf("one two three"))

        assertTrue(taken.isEmpty())
        assertTrue(wire.sent.isEmpty())
    }
}
