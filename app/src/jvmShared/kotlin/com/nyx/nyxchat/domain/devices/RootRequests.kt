package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.invite.usecase.RequestWithQrUseCase
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** What a linked device may ask the main device to do with a root (protocol 7.7, `ask`). Each answers null when it did not work. */
interface RootOps {

    /** A new code to show: the invite a contact scans, as the main device made it. */
    suspend fun showCode(): String?

    /** Takes what a contact showed: a word code, or the text of a contact's QR code or invite link. What came of it. */
    suspend fun takeCode(code: String): RequestWithQrUseCase.Outcome

    /** A new group called [name] with the contacts [members] (their DIDs in our chats with them) invited; its id. */
    suspend fun createGroup(name: String, members: List<String>): String?

    /** Invites the contacts [members] (their DIDs in our chats with them) into the group [groupId]; false when one of the invites did not go. */
    suspend fun inviteToGroup(groupId: String, members: List<String>): Boolean

    /**
     * Accepts the invite [inviteId], a row id of the device that asks. Where that one names the [groupId] and the [inviterDid] too
     * (1.0 does not), our own invite of those is the one accepted, since an invite that came after linking has a row id of its own here.
     */
    suspend fun acceptGroup(inviteId: String, groupId: String?, inviterDid: String?): Boolean

    /** The QR text of a LAN transfer of the history, in link mode, or null when this device cannot listen. */
    suspend fun history(): String?

    /** Sends the device lists still queued for the chat [conversationId]; the recipients whose list is still queued after. */
    suspend fun announce(conversationId: String): List<String>

    /** Whether the chat [conversationId] speaks from a mailbox, so a frame of it may not follow an ask that names it. */
    suspend fun staysOffMain(conversationId: String): Boolean
}

/** An `announce` the main device has done, answered when no ask waited for it any more, as after a lock. */
fun interface LateAnnouncements {
    /** [result] is that of the answer for the chat [conversationId]. */
    fun announcedLate(conversationId: String, result: JSONObject)

    companion object {
        val None = LateAnnouncements { _, _ -> }
    }
}

/**
 * How a linked device gets a new contact or group: it holds no root key and so cannot make a root, so it asks
 * the main device ([ask]) and the main device answers ([take]) with its existing use case. The screen says
 * "Waiting for your main device" while it waits, and an answer that does not come in time is a [Reply.TimedOut].
 */
@Singleton
class RootRequests @Inject constructor(
    private val devices: DeviceBook,
    private val outbox: SyncQueue,
    private val ops: RootOps,
    private val maximum: MaxAnonymityMode,
    private val mainLevel: MainDeviceLevel,
    private val arrival: HistoryArrival,
    @ApplicationScope private val scope: CoroutineScope,
    private val late: dagger.Lazy<LateAnnouncements> = dagger.Lazy { LateAnnouncements.None },
    private val clock: LinkClock,
) : AppLockCleanup {

    sealed interface Reply {
        /** [atMs] is when the answer to [askForHistory] came, by [LinkClock]. */
        class Done(val result: JSONObject, val atMs: Long = 0) : Reply {
            override fun toString() = "Done"
        }

        /** The main device answered that it could not. [old]: a [ERROR_STALE] of an [askOnce] that had lain too long to be served. */
        class Failed(val error: String, val old: Boolean = false) : Reply {
            override fun toString() = "Failed($error)"
        }

        /** This device is not a linked one: it has no main device to ask. */
        data object NoMainDevice : Reply

        /** No answer came: the main device is off or out of reach. */
        data object TimedOut : Reply
    }

    /** An ask on its way: its id, when it was made, by the wall clock and by [LinkClock], and its answer to come. */
    private class Sent(val id: String, val atMs: Long, val madeMs: Long, val answer: CompletableDeferred<Answer>)

    private class Kept(val answer: Answer, val atMs: Long)

    private val waiting = ConcurrentHashMap<String, Sent>()

    /**
     * The asks served in this run of the app, by device and id: null while one is worked on, then how it ended, for one that
     * [MAKES_SOMETHING]. No code, no transfer secret and nothing an answer named stays here, so a lock has nothing to drop, and
     * every erase ends the process.
     */
    private val served = LinkedHashMap<String, Answer?>()

    /** The `announce` asks being served, the last of each chat: one of a chat runs at a time, and a lock ends them all. */
    private val announcing = HashMap<String, Job>()

    /** The asks of [askOnce] that have no answer yet, by what they ask for. */
    private val unanswered = ConcurrentHashMap<String, Sent>()

    /** How far the clock of the main device is ahead of ours, as its last [ERROR_STALE] told: what an ask says its time is goes by it. */
    @Volatile private var mainAheadMs = 0L

    /** The ask of [askForHistory] while it is being sent: its answer can be here before the send has returned. */
    @Volatile private var leaving: String? = null

    /** The answers for [historyAnswer]: one that nobody waits for is kept for the next that does. */
    private val historyAnswers = Channel<Kept>(HISTORY_ANSWERS_KEPT, BufferOverflow.DROP_OLDEST)

    /**
     * Asks the main device to run [op] with [args], and waits up to [timeoutMs] for its answer. What [refusedHere] names is not sent:
     * the answer here is the main device's own [ERROR_MAIN_ONLY].
     */
    suspend fun ask(op: String, args: JSONObject = JSONObject(), timeoutMs: Long = TIMEOUT_MS): Reply {
        if (refusedHere(op)) return Reply.Failed(ERROR_MAIN_ONLY)
        val main = mainDevice() ?: return Reply.NoMainDevice
        val sent = send(main, op, args)
        try {
            return sent.reply(timeoutMs)
        } finally {
            waiting.remove(sent.id)
        }
    }

    /**
     * Like [ask], for what must not be done twice. The ask carries its time, `at`, and the main device can still serve it after
     * the wait here ran out: until it is too old for that, the same [op] and [args] wait for that ask and send no other.
     * [later] runs with an answer that comes after the wait. `at` is by the clock of the main device where that one has told it. An `announce` of another chat stays waited for however old it is:
     * what waits on its answer has nothing else to bring it back before the next connect.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun askOnce(op: String, args: JSONObject, timeoutMs: Long = TIMEOUT_MS, nowMs: Long = System.currentTimeMillis(), later: ((Reply) -> Unit)? = null): Reply {
        if (refusedHere(op)) return Reply.Failed(ERROR_MAIN_ONLY)
        val main = mainDevice() ?: return Reply.NoMainDevice
        val what = "$op $args"
        unanswered.filter { nowMs - it.value.atMs > ASK_MAX_AGE_MS && (it.key == what || !it.key.startsWith(ANNOUNCE_KEY)) }.keys.forEach(::forget)
        val sent = unanswered[what] ?: send(main, op, args.put("at", nowMs + mainAheadMs), nowMs).also { unanswered[what] = it }
        val reply = sent.aged(sent.reply(timeoutMs))
        if (reply != Reply.TimedOut) {
            forget(what)
        } else if (later != null) {
            sent.answer.invokeOnCompletion { failure ->
                if (failure != null) return@invokeOnCompletion
                // Told: the next ask of the same is a new one
                if (unanswered[what] === sent) forget(what)
                later(sent.aged(replyOf(sent.answer.getCompleted())))
            }
        }
        return reply
    }

    /**
     * Asks the main device for its history; false when there is none to ask. The answer is for [historyAnswer]: the ask lies at the mediator
     * until the main device is opened, which can be long after this app was closed, so [HistoryArrival] keeps it.
     *
     * An ask that waits for nobody ([byPerson] false) dials no mailbox: it goes when the link of the pair comes up by itself. At Maximum it
     * is only queued, whatever the pair is, so that no frame to the main device follows an unlock or a change of the network.
     */
    suspend fun askForHistory(byPerson: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val main = mainDevice() ?: return false
        val late = generateSequence { historyAnswers.tryReceive().getOrNull() }.firstOrNull { it.answer.ok }
        if (late != null) {
            // A code that came late is dialled before another is asked for; a refusal says nothing of now
            historyAnswers.trySend(late)
            return true
        }
        val ask = HistoryAsk(UUID.randomUUID().toString(), nowMs)
        val item = LinkItems.ask(Ask(ask.id, LinkItems.OP_HISTORY, JSONObject()))
        leaving = ask.id
        try {
            when {
                byPerson -> outbox.queueForPerson(main.id, listOf(item))
                atMaximum() -> outbox.queueQuiet(item)
                else -> outbox.queueFor(main.id, listOf(item))
            }
            arrival.ask = ask
        } finally {
            leaving = null
        }
        return true
    }

    /** The person waits for an ask that is out already: where it is still queued it goes now. */
    suspend fun hurryHistory() {
        mainDevice()?.let { outbox.queueForPerson(it.id, emptyList()) }
    }

    /**
     * The answer to [askForHistory], waited for up to [timeoutMs]. A refusal counts only for the ask that is out; a code to dial is taken
     * from the answer to any ask of this device: each opens the same transfer.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun historyAnswer(timeoutMs: Long): Reply = select {
        historyAnswers.onReceive { replyOf(it.answer, it.atMs) }
        onTimeout(timeoutMs) { Reply.TimedOut }
    }

    /**
     * At Maximum, what has the main device make something under a root is done only where the person asks for it: the request on
     * the link pair, and what it makes on a mailbox right after, would tie the account's devices to that chat for the mediator.
     * The history is not one of these: its transfer is on the local network and registers nothing.
     *
     * A linked device goes by the level of its main device, as far as that one has told or this device's own raise has made it
     * ([MainDeviceLevel]), and not by its own, which stays up after the main device's came down. Until either, the ask goes and the
     * main device decides.
     */
    fun refusedHere(op: String): Boolean = op in MAKES_UNDER_A_ROOT && mainLevel.level == PrivacyLevel.MAXIMUM

    /** The main device goes by its own level, and a level that cannot be read reads as Maximum. */
    private fun refusedAsMain(op: String) = op in MAKES_UNDER_A_ROOT && atMaximum()

    private fun atMaximum() = maximum.isLevelChosen && maximum.isOn()

    private suspend fun mainDevice(): OwnDevice? = devices.ownDevices().firstOrNull { it.main }

    private suspend fun send(main: OwnDevice, op: String, args: JSONObject, nowMs: Long = 0): Sent {
        val sent = Sent(UUID.randomUUID().toString(), nowMs, clock.elapsedMs(), CompletableDeferred())
        waiting[sent.id] = sent
        try {
            outbox.queueForPerson(main.id, listOf(LinkItems.ask(Ask(sent.id, op, args))))
        } catch (e: Throwable) {
            waiting.remove(sent.id)
            throw e
        }
        return sent
    }

    private suspend fun Sent.reply(timeoutMs: Long): Reply {
        val answer = withTimeoutOrNull(timeoutMs) { answer.await() } ?: return Reply.TimedOut
        return replyOf(answer)
    }

    private fun replyOf(answer: Answer, atMs: Long = 0) = if (answer.ok) Reply.Done(answer.result, atMs) else Reply.Failed(answer.result.optString("error", ERROR_FAILED))

    /** [reply] to this ask, with whether it had lain too long where it was refused for that. */
    private fun Sent.aged(reply: Reply) = if (reply is Reply.Failed && reply.error == ERROR_STALE) Reply.Failed(ERROR_STALE, old = clock.elapsedMs() - madeMs > ASK_MAX_AGE_MS) else reply

    private fun forget(what: String) {
        unanswered.remove(what)?.let { waiting.remove(it.id) }
    }

    /** A device of ours answered, the main one when [fromMain]. */
    fun onAnswer(answer: Answer, fromMain: Boolean = false) {
        val asked = waiting[answer.id]
        if (asked != null) {
            // The time of the main device is learnt from an ask of now alone: an old one answered late says nothing of the clocks
            if (!answer.ok && answer.result.optString("error") == ERROR_STALE && answer.result.has(FIELD_NOW) && clock.elapsedMs() - asked.madeMs <= ASK_MAX_AGE_MS) {
                mainAheadMs = answer.result.optLong(FIELD_NOW) - System.currentTimeMillis()
            }
            asked.answer.complete(answer)
        } else if (fromMain && answer.ok && answer.result.optString(FIELD_ANNOUNCED).isNotBlank()) {
            late.get().announcedLate(answer.result.optString(FIELD_ANNOUNCED), answer.result)
        } else if (answer.id == leaving || answer.id == arrival.ask?.id || (answer.ok && answer.result.has(FIELD_QR))) {
            // It lies only in memory: were the ask to stand and the app to end before a try reads it, no other would go for hours
            if (answer.ok && answer.id == arrival.ask?.id) arrival.ask = null
            historyAnswers.trySend(Kept(answer, clock.elapsedMs()))
        }
    }

    /**
     * An `ask` came from the linked device [from]: runs it and answers, whatever came of it. Only the main device does. One that comes
     * again, as when its frame runs again, is not run again: its answer is sent again, or comes from the run still under way.
     */
    suspend fun take(from: OwnDevice, ask: Ask, nowMs: Long = System.currentTimeMillis()) {
        if (!devices.isMain() || from.main) return
        // Sends to every contact of a chat and waits for each: not in the way of what else arrives
        if (ask.op == LinkItems.OP_ANNOUNCE) return announceBeside(from, ask, nowMs)
        val key = "${from.id} ${ask.id}"
        val before = synchronized(served) {
            if (key in served) {
                served[key] ?: return
            } else {
                served[key] = null
                if (served.size > MAX_SERVED) served.remove(served.keys.first())
                null
            }
        }
        // Part of what the person asked for on the other device, on the same link pair: that device is waiting
        outbox.queueForPerson(from.id, listOf(LinkItems.answer(before ?: serve(key, ask, nowMs))))
    }

    /** Runs an `announce` in the application scope and answers when it is done, until a lock. It makes nothing, so one that comes again runs again. */
    private fun announceBeside(from: OwnDevice, ask: Ask, nowMs: Long) {
        val chat = ask.args.optString("conv")
        synchronized(announcing) {
            val before = announcing[chat]
            val job = scope.launch(start = CoroutineStart.LAZY) {
                before?.join()
                try {
                    // One that waited behind another of its chat can be of a device removed since
                    if (devices.ownDeviceById(from.id) == null) return@launch
                    outbox.queueForPerson(from.id, listOf(LinkItems.answer(serve("${from.id} ${ask.id}", ask, nowMs))))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!e.isLockRefusal()) Logger.w(TAG, "An announcement was not answered: ${e.javaClass.simpleName}")
                }
            }
            announcing[chat] = job
            job.invokeOnCompletion { synchronized(announcing) { announcing.remove(chat, job) } }
            job.start()
        }
    }

    /** The asks and the runs of `announce` end with the session: what waited for one is asked for again at the next connect. */
    override suspend fun onLocked() {
        synchronized(announcing) { announcing.values.toList() }.forEach { it.cancel() }
        unanswered.keys.filter { it.startsWith(ANNOUNCE_KEY) }.forEach(::forget)
        mainAheadMs = 0
    }

    private suspend fun serve(key: String, ask: Ask, nowMs: Long): Answer {
        val answer = try {
            // Before any work: a linked device on an older app still asks
            if (refusedAsMain(ask.op)) failed(ask.id, ERROR_MAIN_ONLY) else run(ask, nowMs)
        } catch (e: CancellationException) {
            synchronized(served) { served.remove(key) }
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A request of a linked device failed: ${e.javaClass.simpleName}")
            failed(ask.id, ERROR_FAILED)
        }
        // Any other ask runs again, which makes nothing twice
        synchronized(served) { if (ask.op in MAKES_SOMETHING) served[key] = outcomeOf(answer) else served.remove(key) }
        return answer
    }

    private fun outcomeOf(answer: Answer) = Answer(answer.id, answer.ok, JSONObject().apply { answer.result.opt("error")?.let { put("error", it) } })

    private suspend fun run(ask: Ask, nowMs: Long): Answer = when (ask.op) {
        LinkItems.OP_SHOW_CODE -> ops.showCode()?.let { done(ask.id, JSONObject().put("code", it)) } ?: failed(ask.id, ERROR_FAILED)
        LinkItems.OP_TAKE_CODE -> {
            val code = ask.args.optString("code").takeIf { it.isNotBlank() }
            if (code == null) {
                failed(ask.id, ERROR_FAILED)
            } else {
                when (val taken = ops.takeCode(code)) {
                    is RequestWithQrUseCase.Outcome.Sent -> done(ask.id, JSONObject().put("conv", taken.conversation))
                    RequestWithQrUseCase.Outcome.Invalid -> failed(ask.id, ERROR_INVALID)
                    RequestWithQrUseCase.Outcome.Known -> failed(ask.id, ERROR_KNOWN)
                    RequestWithQrUseCase.Outcome.Failed -> failed(ask.id, ERROR_FAILED)
                }
            }
        }
        LinkItems.OP_CREATE_GROUP -> {
            val name = ask.args.optString("name").takeIf { it.isNotBlank() }
            val members = ask.args.optJSONArray("members")?.let(::strings).orEmpty()
            when {
                // 1.0 sends no time with this ask
                ask.args.has("at") && isStale(ask, nowMs) -> stale(ask.id, nowMs)
                name == null -> failed(ask.id, ERROR_FAILED)
                else -> ops.createGroup(name, members)?.let { done(ask.id, JSONObject().put("group_id", it)) } ?: failed(ask.id, ERROR_FAILED)
            }
        }
        LinkItems.OP_INVITE_GROUP -> {
            val id = ask.args.optString("group_id").takeIf { it.isNotBlank() }
            val members = ask.args.optJSONArray("members")?.let(::strings).orEmpty()
            when {
                isStale(ask, nowMs) -> stale(ask.id, nowMs)
                id != null && members.isNotEmpty() && ops.inviteToGroup(id, members) -> done(ask.id, JSONObject())
                else -> failed(ask.id, ERROR_FAILED)
            }
        }
        LinkItems.OP_ACCEPT_GROUP -> {
            val id = ask.args.optString("group_id").takeIf { it.isNotBlank() }
            if (id != null && ops.acceptGroup(id, ask.args.optString("group").takeIf { it.isNotBlank() }, ask.args.optString("inviter").takeIf { it.isNotBlank() })) done(ask.id, JSONObject()) else failed(ask.id, ERROR_FAILED)
        }
        LinkItems.OP_HISTORY -> ops.history()?.let { done(ask.id, JSONObject().put(FIELD_QR, it)) } ?: failed(ask.id, ERROR_FAILED)
        LinkItems.OP_ANNOUNCE -> {
            val conversation = ask.args.optString("conv").takeIf { it.isNotBlank() }
            when {
                // A frame to one chat alone would tell the mediator which pair it is: there a list waits for a frame of its chat
                atMaximum() -> failed(ask.id, ERROR_MAIN_ONLY)
                // One asked long ago: the device that asked may be closed, and the list would leave for nothing and wake its contacts
                isStale(ask, nowMs) -> stale(ask.id, nowMs)
                conversation == null -> failed(ask.id, ERROR_FAILED)
                // Below Maximum too a chat can still be on a mailbox, and a list sent from there follows the ask in time
                ops.staysOffMain(conversation) -> failed(ask.id, ERROR_MAIN_ONLY)
                else -> done(ask.id, owedOf(ops.announce(conversation)).put(FIELD_ANNOUNCED, conversation))
            }
        }
        else -> failed(ask.id, ERROR_UNSUPPORTED)
    }

    private fun owedOf(recipients: List<String>) = JSONObject().apply { if (recipients.isNotEmpty()) put(FIELD_OWED, JSONArray(recipients)) }

    /** An ask can wait hours for this device, and the person has long given up on it by then. */
    private fun isStale(ask: Ask, nowMs: Long) = abs(nowMs - ask.args.optLong("at", 0)) > ASK_MAX_AGE_MS

    private fun done(id: String, result: JSONObject) = Answer(id, true, result)

    private fun failed(id: String, error: String) = Answer(id, false, JSONObject().put("error", error))

    /** Tells the time here with the refusal, by which the next ask can name its own: two clocks far apart would refuse for ever. */
    private fun stale(id: String, nowMs: Long) = Answer(id, false, JSONObject().put("error", ERROR_STALE).put(FIELD_NOW, nowMs))

    private fun strings(array: JSONArray): List<String> = (0 until minOf(array.length(), MAX_MEMBERS)).mapNotNull { (array.opt(it) as? String)?.takeIf(String::isNotBlank) }

    companion object {
        const val TIMEOUT_MS = 60_000L
        const val ERROR_FAILED = "failed"
        const val ERROR_UNSUPPORTED = "unsupported"
        const val ERROR_INVALID = "invalid"
        const val ERROR_KNOWN = "known"

        /** The main device does this only when the person asks it there. */
        const val ERROR_MAIN_ONLY = "main-only"

        /** The request was made too long ago by the clock of the main device, or ahead of it. */
        const val ERROR_STALE = "stale"

        /** In a [ERROR_STALE] answer: the time of the main device, in unix milliseconds. */
        const val FIELD_NOW = "now"

        /** In the answer to `announce`: the recipients whose list is still queued here. */
        const val FIELD_OWED = "owed"

        /** In the answer to `announce`, and in no other: the chat it was asked for. */
        const val FIELD_ANNOUNCED = "announced"
        private const val ANNOUNCE_KEY = "${LinkItems.OP_ANNOUNCE} "
        private val MAKES_SOMETHING = setOf(LinkItems.OP_TAKE_CODE, LinkItems.OP_CREATE_GROUP, LinkItems.OP_ACCEPT_GROUP, LinkItems.OP_INVITE_GROUP)
        private val MAKES_UNDER_A_ROOT = setOf(LinkItems.OP_SHOW_CODE, LinkItems.OP_TAKE_CODE, LinkItems.OP_CREATE_GROUP, LinkItems.OP_ACCEPT_GROUP, LinkItems.OP_INVITE_GROUP)

        /** In the answer to a `history` ask: the code to dial. */
        const val FIELD_QR = "qr"
        private const val HISTORY_ANSWERS_KEPT = 8
        private const val MAX_MEMBERS = 100
        private const val MAX_SERVED = 64
        private const val ASK_MAX_AGE_MS = 10 * 60 * 1_000L
        private const val TAG = "DEVICE_LINK"
    }
}
