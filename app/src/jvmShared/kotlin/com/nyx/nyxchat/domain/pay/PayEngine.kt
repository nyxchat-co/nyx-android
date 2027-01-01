package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** Starts the engine's work for one authenticated connection; the socket's initializer runs it beside the outbox sweep. */
fun interface PaySession {
    suspend fun run()

    /** Runs again what a session starts with each time a month turns while the session is open, and then [turned]. Ends only when it is cancelled. */
    suspend fun followMonths(turned: () -> Unit) = Unit
}

/**
 * The client side of the subscription tokens (`docs/protocols/pay.md`): it asks the issuer for the
 * month's batch when the wallet lacks it, and spends tokens on `fund` frames when the mediator
 * refuses a forward for want of a mark. Who funds whom is decided by the send paths; this class
 * only keeps the wallet and the two conversations.
 *
 * The blinding state is stored before the request goes out, together with the exact request, so a
 * crash or a lost answer repeats the same bytes, which the issuer signs again. An issuer that has
 * signed other bytes for the credential (`already_issued`) signs no more for that month: the month is
 * remembered as used up and asked for again once a day, until a batch comes or a new purchase or code
 * is there. `not_entitled` from every credential sets [PayStateStore.lapsed] and
 * stops issuing until [resume]; nothing in the wallet is deleted. Said of next month, asked early, it only
 * means nothing is paid into that month: the month is not asked again until it starts, and nothing lapses.
 */
@Singleton
class PayEngine internal constructor(
    private val wallet: PayWallet,
    private val keys: PayKeys,
    private val crypto: PayCrypto,
    private val issuer: IssueTransport,
    private val funds: FundTransport,
    private val entitlements: Set<EntitlementSource>,
    private val state: PayStateStore,
    private val parking: PayParking,
    private val clock: () -> Long,
    private val pause: suspend (Long) -> Unit,
    private val random: Random,
    private val devices: PayDevices = PayDevices.Alone,
    private val tokensChanged: () -> Unit = {},
    private val markInvites: () -> Unit = {},
    private val chats: ActiveChats = ActiveChats { emptyList() },
    private val background: CoroutineScope? = null,
) : PayFunding,
    PaySession {

    @Inject
    constructor(
        wallet: PayWallet,
        keys: PayKeys,
        crypto: PayCrypto,
        issuer: IssueTransport,
        funds: FundTransport,
        entitlements: @JvmSuppressWildcards Set<EntitlementSource>,
        state: PayStateStore,
        parking: PayParking,
        devices: PayDevices,
        status: dagger.Lazy<ObserveSubscriptionUseCase>,
        invites: dagger.Lazy<InviteRepository>,
        chats: ActiveChats,
        @com.nyx.nyxchat.di.WebSocketScope background: CoroutineScope,
    ) : this(
        wallet, keys, crypto, issuer, funds, entitlements, state, parking, System::currentTimeMillis, { delay(it) }, Random.Default, devices,
        { status.get().refresh() }, { invites.get().markInvites() }, chats, background,
    )

    private val issueLock = Mutex()
    private val fundLock = Mutex()
    private val giveLock = Mutex()
    private val catchUpLock = Mutex()

    /** Months not started yet that no credential is paid into. */
    private val unpaidAhead = HashSet<String>()
    private val acknowledged = HashSet<String>()
    private var catchingUp: Job? = null

    /** The mailboxes whose catch-up waits for its time in this process. */
    private val waitingMailboxes = ConcurrentHashMap.newKeySet<String>()

    /** Whether the issuer said no credential of this person is entitled. A banner of the paywall lane reads it. */
    val lapsed: Boolean get() = state.lapsed

    override suspend fun run() {
        parking.restore()
        pass()
    }

    private suspend fun pass() {
        // With the tokens the wallet holds already, before any wait; a batch that arrives asks again
        catchUp()
        var hold = issueAll(immediate = false, sleepHolds = false)
        // The renewal may wait for hours, and the linked devices do not
        giveToDevices()
        renewFunding()
        while (hold != null) {
            pause(hold)
            hold = issueAll(immediate = false, sleepHolds = false)
            giveToDevices()
            renewFunding()
        }
    }

    /**
     * The first pass of a month waits the same random time as [markChats] does on the first day, so the phones with an open
     * session do not all ask at midnight. The month is the mediator's while its connection is up. The clock is looked at every
     * [MONTH_CHECK_MS], as a wait does not count the time a phone sleeps, and every minute while this phone's is ahead.
     */
    override suspend fun followMonths(turned: () -> Unit) {
        fun month() = funds.sessionEpoch() ?: PayEpoch.of(clock())
        var epoch = month()
        while (true) {
            val current = month()
            if (current == PayEpoch.next(epoch)) {
                val now = clock()
                val wait = chatsNotBefore(current, now) - now
                if (wait > 0) pause(wait)
                turned()
                pass()
            }
            epoch = current
            pause((PayEpoch.startMillis(PayEpoch.next(current)) - clock()).coerceIn(MINUTE_MS, MONTH_CHECK_MS))
        }
    }

    /** Lifts a lapse after a new purchase or a redeemed code, and issues at once: the renewal wait is for a month's turn, not for a new purchase. */
    suspend fun resume() {
        state.lapsed = false
        issueLock.withLock { unpaidAhead.clear() }
        PayEpoch.wanted(clock()).forEach { state.setNotBefore("$WAIT$it", 0) }
        forgetUsedUp(PayEpoch.of(clock()))
        ensureIssued(immediate = true)
        catchUp()
    }

    /**
     * Issues the batch of this month, and of next month from a week before it starts, for each epoch
     * the wallet has none of. A renewal of a month that has not started waits a random time of up to
     * [RENEWAL_SPREAD_MS] first, so renewals do not bunch at the month's turn; a month that has started
     * is asked for at once, and so is a first activation. The time is drawn once for an epoch and stored as "not before", so a reconnect neither
     * draws again nor starts the wait over. No wait, of the renewal or of a rate limit, is spent
     * while holding [issueLock], so [resume] is never held back by one.
     */
    suspend fun ensureIssued(immediate: Boolean = false) {
        issueAll(immediate, sleepHolds = true)
    }

    /** Issues like [ensureIssued]; with [sleepHolds] false, a wait that is only the issuer's `too_early` hold is returned and not slept. */
    private suspend fun issueAll(immediate: Boolean, sleepHolds: Boolean): Long? {
        // A linked device holds no credential: the main device's batch is given to it
        if (!devices.isMain()) return null
        var waited = immediate
        var rateLimited = 0
        while (true) {
            val wait = issueLock.withLock { issueOnce(waited) } ?: return null
            if (wait.rateLimited) {
                if (rateLimited++ >= RATE_LIMIT_RETRIES) return null
            } else if (immediate) {
                return null
            } else if (wait.held && !sleepHolds) {
                return wait.millis
            }
            pause(wait.millis)
            // The renewal's time has come; a rate limit leaves the renewal as it was
            waited = waited || !wait.rateLimited
        }
    }

    /**
     * Shows [credential] alone to the issuer, for the epoch still missing or else the current one, and says what the issuer
     * said of it: a code typed by the person must not be told "accepted" because another credential covers the month. A
     * refusal does not lapse the person, and a credential the issuer signed before for other bytes is neither accepted nor refused.
     * A lapse is lifted until the answer is in: it spoke of the credentials before this one, and it would stop the retry of an
     * answer the network or the lock lost.
     */
    suspend fun issueWith(credential: Credential): IssueResult = issueLock.withLock {
        if (!devices.isMain()) return@withLock IssueResult.UNKNOWN
        val wasLapsed = state.lapsed
        state.lapsed = false
        val now = clock()
        // Nor do the batches used up under the others say anything of this code
        val wasUsedUp = listOf(PayEpoch.of(now), PayEpoch.next(PayEpoch.of(now))).filter { state.usedUp(it) }
        forgetUsedUp(PayEpoch.of(now))
        val epoch = PayEpoch.wanted(now).firstOrNull { wallet.tokenCount(it) == 0 } ?: PayEpoch.of(now)
        fun putBack() = wasUsedUp.forEach { state.setUsedUp(it, true) }
        val pending = pendingFor(epoch, credential)
        if (pending == null) {
            putBack()
            return@withLock IssueResult.UNKNOWN
        }
        val result = when (val reply = issuer.post(credential, epoch, pending.request)) {
            is IssueReply.Signed -> if (settle(epoch, pending, reply, credential)) IssueResult.ISSUED else IssueResult.UNKNOWN
            is IssueReply.Unreachable -> IssueResult.UNKNOWN
            is IssueReply.Refused -> when (reply.code) {
                NOT_ENTITLED -> {
                    forgetLifetime(credential)
                    state.lapsed = wasLapsed
                    IssueResult.REFUSED
                }
                // Said of a code only once the issuer found it paid, so the old lapse stays lifted
                ALREADY_ISSUED -> {
                    dropPending(epoch)
                    markUsedUp(epoch)
                    IssueResult.ALREADY_ISSUED
                }
                TOO_EARLY -> IssueResult.NOT_YET
                else -> IssueResult.UNKNOWN
            }
        }
        // A code that was refused, or not answered at all, says nothing of the batches used up
        if (result == IssueResult.REFUSED || result == IssueResult.UNKNOWN) putBack()
        result
    }

    private class Wait(val millis: Long, val rateLimited: Boolean, val held: Boolean = false)

    private sealed interface Step {
        data object Next : Step

        data object Halt : Step

        class Retry(val millis: Long) : Step

        class Later(val millis: Long) : Step
    }

    /** One pass over the missing epochs; the wait to make before the next pass, or null when nothing is left to do. */
    private suspend fun issueOnce(renewalDue: Boolean): Wait? {
        val now = clock()
        val credentials = entitlements.flatMap { it.credentials() }.sortedBy { it.kind == CODE }
        presentUnacknowledged(credentials, now)?.let { return it }
        if (state.lapsed) {
            liftLapse(credentials, now)?.let { return it }
            if (state.lapsed) return null
        }
        val current = PayEpoch.of(now)
        val missing = PayEpoch.wanted(now).filter { !heldAsUsedUp(it, now) && (it == current || it !in unpaidAhead) && wallet.tokenCount(it) == 0 }
        if (missing.isEmpty()) return null
        if (credentials.isEmpty()) return null
        val renewing = !renewalDue && wallet.hasAnyTokens()
        var renewalWait: Long? = null
        var holdWait: Long? = null
        for (epoch in missing) {
            val held = (state.notBefore("$WAIT$epoch") ?: 0L) - now
            if (held > 0) {
                holdWait = minOf(holdWait ?: held, held)
                continue
            }
            // The spread is for the early batch of the next month; a month that has started is asked for at once
            if (renewing && epoch != PayEpoch.of(now) && wallet.pending(epoch) == null) {
                val wait = notBeforeOf("issue-$epoch", now) - now
                if (wait > 0) {
                    renewalWait = minOf(renewalWait ?: wait, wait)
                    continue
                }
            }
            when (val step = issue(epoch, credentials)) {
                Step.Next -> Unit
                Step.Halt -> break
                is Step.Retry -> return Wait(step.millis, rateLimited = true)
                is Step.Later -> {
                    holdWait = minOf(holdWait ?: step.millis, step.millis)
                    break
                }
            }
        }
        wallet.dropBefore(PayEpoch.of(now))
        val next = listOfNotNull(renewalWait, holdWait).minOrNull() ?: return null
        return Wait(next, rateLimited = false, held = renewalWait == null)
    }

    /**
     * A store purchase the store has not seen acknowledged is shown to the issuer at once, which acknowledges
     * it while it checks it, whether or not another credential already covers the month: Play refunds it
     * after three days. It is a batch like any other, for the epoch still missing or else the current one,
     * and no renewal wait comes before it. A refusal does not lapse the person, as the other credentials may
     * be entitled. Once per process for each purchase, unless the issuer could not be reached.
     */
    private suspend fun presentUnacknowledged(credentials: List<Credential>, now: Long): Wait? {
        val fresh = credentials.filter { it.unacknowledged && sha256(it.value.toByteArray()).toHex() !in acknowledged }
        if (fresh.isEmpty()) return null
        val epoch = PayEpoch.wanted(now).firstOrNull { wallet.tokenCount(it) == 0 } ?: PayEpoch.of(now)
        when (val step = issue(epoch, fresh, lapseOnRefusal = false)) {
            Step.Next -> fresh.forEach { acknowledged += sha256(it.value.toByteArray()).toHex() }
            Step.Halt -> Unit
            is Step.Retry -> return Wait(step.millis, rateLimited = true)
            is Step.Later -> return Wait(step.millis, rateLimited = false, held = true)
        }
        return null
    }

    /**
     * A lapse that is over: the month's tokens are here, which only 1.0.0 took for a lapse when next month was refused early,
     * or a store purchase or a code kept here is paid again and the issuer signs for it. Neither tells the app when it comes
     * back, so the issuer is asked about them, once a day.
     */
    private suspend fun liftLapse(credentials: List<Credential>, now: Long): Wait? {
        val epoch = PayEpoch.of(now)
        if (wallet.tokenCount(epoch) > 0) {
            state.lapsed = false
            tokensChanged()
            return null
        }
        val bought = credentials.filter { it.renewable }
        // More than a day away is a clock that was set back
        val held = (state.notBefore(LAPSE_ASKED) ?: 0L) - now in 1..DAY_MS
        if (bought.isEmpty() || held) return null
        val step = issue(epoch, bought)
        if (step is Step.Next || step is Step.Later) state.setNotBefore(LAPSE_ASKED, now + DAY_MS)
        return (step as? Step.Retry)?.let { Wait(it.millis, rateLimited = true) }
    }

    /** A month used up is asked for again at most once a day, under a key of its own, so the next month's batch is not delayed. */
    private fun heldAsUsedUp(epoch: String, now: Long): Boolean = (state.notBefore("$USED_UP$epoch") ?: 0L) - now in 1..DAY_MS

    private fun markUsedUp(epoch: String) {
        state.setUsedUp(epoch, true)
        tokensChanged()
    }

    /** A new purchase or code may give a batch where the others had theirs. */
    private fun forgetUsedUp(current: String) = listOf(current, PayEpoch.next(current)).forEach {
        state.setUsedUp(it, false)
        state.setNotBefore("$USED_UP$it", 0)
    }

    /** Waits [holdMarks] out and says whether there was anything to wait for. Looks at the clock every [MONTH_CHECK_MS], like [followMonths]. */
    private suspend fun awaitHold(): Boolean {
        var waited = false
        repeat((RENEWAL_SPREAD_MS / MONTH_CHECK_MS).toInt() + 1) {
            val held = heldFor(clock())
            if (held == 0L) return waited
            pause(minOf(held, MONTH_CHECK_MS))
            waited = true
        }
        return waited
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** The time a renewal under [key] may start, drawn the first time it is asked and kept after. */
    private fun notBeforeOf(key: String, now: Long, spread: Long = RENEWAL_SPREAD_MS): Long = state.notBefore(key) ?: (now + random.nextLong(spread)).also { state.setNotBefore(key, it) }

    private fun chatsNotBefore(epoch: String, now: Long): Long = notBeforeOf("chats-$epoch", now, CATCH_UP_SPREAD_MS)

    /**
     * Marks nobody waits for stay away from a batch that has just arrived: between [BATCH_HOLD_MIN_MS] and
     * [RENEWAL_SPREAD_MS] after it. The issuer sees the purchase and the mediator the marks, and a burst of marks seconds
     * after a purchase would say whose account paid. A mark the mediator refused a send for, and that of an invite made just
     * now, do not wait.
     */
    private fun holdMarks(now: Long) = state.setNotBefore(HELD, now + BATCH_HOLD_MIN_MS + random.nextLong(RENEWAL_SPREAD_MS - BATCH_HOLD_MIN_MS))

    /** What is left of [holdMarks]; more than it ever draws is a clock that was set back. */
    private fun heldFor(now: Long): Long = ((state.notBefore(HELD) ?: 0L) - now).takeIf { it in 1..RENEWAL_SPREAD_MS } ?: 0L

    private suspend fun issue(epoch: String, credentials: List<Credential>, lapseOnRefusal: Boolean = true): Step {
        var playUsedUp = false
        var paidUsedUp = false
        var notYet = false
        for (credential in inTurn(epoch, credentials)) {
            val pending = pendingFor(epoch, credential) ?: return Step.Halt
            when (val reply = issuer.post(credential, epoch, pending.request)) {
                is IssueReply.Signed -> return if (settle(epoch, pending, reply, credential)) Step.Next else Step.Halt
                is IssueReply.Unreachable -> return Step.Halt
                is IssueReply.Refused -> when (reply.code) {
                    NOT_ENTITLED -> forgetLifetime(credential)
                    RATE_LIMITED -> return Step.Retry(RATE_LIMIT_WAIT_MS)
                    TOO_EARLY -> notYet = true
                    // The issuer signed other bytes for this credential: another credential may still be signed for these
                    ALREADY_ISSUED -> if (credential.kind == PLAY_KIND) playUsedUp = true else paidUsedUp = true
                    else -> {
                        Logger.w(TAG, "The issuer refused a batch: ${reply.code}")
                        return Step.Halt
                    }
                }
            }
        }
        if (notYet) {
            val wait = RENEWAL_SPREAD_MS + random.nextLong(RENEWAL_SPREAD_MS)
            state.setNotBefore("$WAIT$epoch", clock() + wait)
            return Step.Later(wait)
        }
        // No other credential's refusal is a lapse then, as a person who pays is never called lapsed. Only a code's answer lifts
        // one: the issuer says this of a Play purchase before it asks Google
        if (paidUsedUp || playUsedUp) {
            dropPending(epoch)
            if (paidUsedUp) state.lapsed = false
            // Only purchases Play has not seen acknowledged were shown: the others were not asked
            if (lapseOnRefusal) {
                markUsedUp(epoch)
                state.setNotBefore("$USED_UP$epoch", clock() + DAY_MS)
            }
            return Step.Next
        }
        if (!lapseOnRefusal) return Step.Next
        if (epoch != PayEpoch.of(clock())) {
            unpaidAhead += epoch
            return Step.Next
        }
        state.lapsed = true
        state.setNotBefore(LAPSE_ASKED, clock() + DAY_MS)
        return Step.Halt
    }

    /**
     * The batch of [epoch] blinded for [credential]. A request belongs to the one credential it was first sent
     * under: any other credential is shown fresh bytes, so no two credentials ever see the same request. The owner
     * is written after the batch is saved and before anything is sent; a batch without a matching owner is foreign.
     */
    private suspend fun pendingFor(epoch: String, credential: Credential): PendingBatch? {
        val kept = wallet.pending(epoch)
        if (kept != null && state.pendingOwner(epoch) == tagOf(kept.request, credential)) return kept
        if (kept != null) dropPending(epoch)
        val blinded = keys.blind(epoch) ?: return null
        val batch = PendingBatch(blinded.state, blinded.request)
        wallet.savePending(epoch, batch, sha256(blinded.request))
        state.setPendingOwner(epoch, tagOf(blinded.request, credential))
        return batch
    }

    /** The owner tag: the request as sent, bound to the one credential it was blinded for. */
    private fun tagOf(request: ByteArray, credential: Credential): String = sha256(request + credential.kind.toByteArray() + 0 + credential.value.toByteArray()).toHex()

    private suspend fun dropPending(epoch: String) {
        wallet.dropPending(epoch)
        state.clearPendingOwner(epoch)
    }

    /** The credential the held request belongs to goes first, so its signed-but-unanswered request is repeated before any other is asked; then store purchases, then codes. */
    private suspend fun inTurn(epoch: String, credentials: List<Credential>): List<Credential> {
        val kept = wallet.pending(epoch)
        val tag = state.pendingOwner(epoch)
        return credentials.sortedBy { c ->
            when {
                kept != null && tag == tagOf(kept.request, c) -> 0
                c.kind != CODE -> 1
                else -> 2
            }
        }
    }

    private suspend fun settle(epoch: String, pending: PendingBatch, reply: IssueReply.Signed, credential: Credential): Boolean {
        val tokens = try {
            crypto.finalize(pending.state, reply.response)
        } catch (e: PayCryptoException) {
            Logger.w(TAG, "A batch was not finalized: ${e.code}")
            if (e.code == PayCryptoException.BAD_STATE) dropPending(epoch)
            return false
        }
        wallet.settleIssue(epoch, tokens)
        state.clearPendingOwner(epoch)
        state.setUsedUp(epoch, false)
        if (credential.kind == CODE && reply.paidThrough == LIFETIME_DAY) {
            state.lifetimeOwner = lifetimeTag(credential)
        } else {
            keepPaidThrough(credential.kind, reply.paidThrough)
        }
        state.lapsed = false
        holdMarks(clock())
        tokensChanged()
        catchUp()
        return true
    }

    private fun lifetimeTag(credential: Credential): String = sha256(credential.value.toByteArray()).toHex()

    /** The refusal of the code that made this install lifetime ends it; a refusal of any other credential leaves it. */
    private fun forgetLifetime(credential: Credential) {
        if (state.lifetimeOwner == lifetimeTag(credential)) state.lifetimeOwner = null
    }

    /** A code keeps the later date it was told. A store purchase keeps the latest, unless its last paid day is already past: that is a grace period, not the end of what was paid. */
    private fun keepPaidThrough(kind: String, date: LocalDate?) {
        date ?: return
        val held = state.paidThrough(kind)
        val today = Instant.ofEpochMilli(clock()).atZone(ZoneOffset.UTC).toLocalDate()
        val keep = if (kind == CODE) held == null || date > held else date.minusDays(1) > today
        if (keep) state.setPaidThrough(kind, date)
    }

    /**
     * In the week before an epoch ends, marks again for the next epoch the DIDs this device marked in this one, so a chat does
     * not stop at the turn of the month: those of chats with traffic in this month, most recent first ([toRenew]). It waits a
     * random time of up to [RENEWAL_SPREAD_MS] first, drawn once and stored like the renewal of the batch, and does nothing
     * until the next epoch's tokens are in the wallet and [holdMarks] is over.
     */
    private suspend fun renewFunding() {
        val now = clock()
        val current = PayEpoch.of(now)
        val next = PayEpoch.next(current)
        if (next !in PayEpoch.wanted(now) || wallet.tokenCount(next) == 0) return
        awaitHold()
        // A phone restored from a backup has none of this month's marks to renew until its chats are asked for
        markChats()
        if (toRenew(current, next, mailbox = null).isEmpty()) return
        val wait = notBeforeOf("fund-$next", clock()) - clock()
        if (wait > 0) pause(wait)
        renew(current, next, mailbox = null)
    }

    /** The marks of [current] on the link of [mailbox] (the main connection when null) that [next] has not and that a chat with traffic in [current] still uses, the most recent chat first. */
    private suspend fun toRenew(current: String, next: String, mailbox: String?): List<FundedMark> {
        val marks = wallet.funded(current).filter { it.via == mailbox && !wallet.isFunded(it.did, it.kind, next) }.groupBy { it.did }
        if (marks.isEmpty()) return emptyList()
        val inUse = chats.since(PayEpoch.startMillis(current)).filter { if (mailbox == null) !funds.isMailbox(it.own) else it.own == mailbox }
        return inUse.flatMap { listOf(it.own) + it.peers }.distinct().flatMap { marks[it].orEmpty() }
    }

    private suspend fun renew(current: String, next: String, mailbox: String?) = fundLock.withLock {
        toRenew(current, next, mailbox).groupBy({ it.kind }, { it.did }).forEach { (kind, dids) -> fundIn(next, dids, kind, ownDid = mailbox, group = null) }
    }

    /** The marks the wallet can pay for and that nothing has asked for yet: a new month, a restore, a batch. Nobody waits for them. */
    private fun catchUp() {
        markInvites()
        if (catchingUp?.isActive == true) return
        catchingUp = background?.launch {
            try {
                if (awaitHold()) markInvites()
                markChats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The marks of the chats were not caught up: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Marks for this month our own DID and the peers' of every chat with traffic in this month or the last, most recent first,
     * when they have no mark yet, and leaves [CHAT_RESERVE] tokens for new contacts. The chats come from the chat tables, so
     * it works when the marks of last month are gone. On the first day of a month it waits a random time of up to
     * [CATCH_UP_SPREAD_MS], drawn once; on any other day it starts at once, and never while [holdMarks] holds it. Chats on a
     * mailbox are left to [renewVia].
     */
    suspend fun markChats() = catchUpLock.withLock {
        val epoch = funds.sessionEpoch() ?: return@withLock
        val now = clock()
        if (heldFor(now) > 0) return@withLock
        val missing = chats.since(PayEpoch.startMillis(PayEpoch.previous(epoch))).filterNot { funds.isMailbox(it.own) }
            .flatMap { listOf(it.own) + it.peers }.distinct().filterNot { wallet.isFunded(it, MarkKind.IN, epoch) }
        val due = missing.take((wallet.countFor(epoch, via = null) - CHAT_RESERVE).coerceAtLeast(0))
        if (due.isEmpty()) return@withLock
        if (now - PayEpoch.startMillis(epoch) < DAY_MS) {
            val wait = chatsNotBefore(epoch, now) - now
            if (wait > 0) pause(wait)
        }
        due.chunked(MAX_ITEMS).forEachIndexed { i, dids ->
            if (i > 0) pause(FRAME_GAP_MS)
            if (funds.sessionEpoch() != epoch) return@withLock
            fundLock.withLock {
                fundIn(epoch, dids.filterNot { wallet.isFunded(it, MarkKind.IN, epoch) }, MarkKind.IN, ownDid = null, group = null)
            }
        }
    }

    /**
     * [markChats] for the one chat of [mailbox], on its own link, at a random time of its own that is drawn once a month and kept
     * under a key of its own ([PayWallet.catchUpAt]). When the link is down at that time nothing is dialled: the first link up
     * after it marks at once.
     *
     * The time is within [MAILBOX_SPREAD_MS] in the first week of a month, when the mailboxes of everybody catch up. Once a
     * batch has arrived in the month only this person's do, and from the end of [holdMarks] on: spread over a day in that week,
     * when a contact without a subscription is refused until the mark stands, and over a week after it. A time that falls in a
     * hold is left to the first link up after the hold.
     */
    private suspend fun markMailboxChat(mailbox: String) {
        val epoch = funds.sessionEpoch(mailbox) ?: return
        if (wallet.countFor(epoch, mailbox) <= CHAT_RESERVE) return
        val chat = chats.since(PayEpoch.startMillis(PayEpoch.previous(epoch))).firstOrNull { it.own == mailbox } ?: return
        if ((chat.peers + mailbox).all { wallet.isFunded(it, MarkKind.IN, epoch) }) return
        val now = clock()
        val at = wallet.catchUpAt(mailbox, epoch) ?: drawCatchUp(epoch, now).also { wallet.setCatchUpAt(mailbox, epoch, it) }
        if (at - now > MAILBOX_SPREAD_MS || !waitingMailboxes.add(mailbox)) return
        try {
            if (at > now) pause(at - now)
        } finally {
            waitingMailboxes.remove(mailbox)
        }
        if (funds.sessionEpoch(mailbox) != epoch || heldFor(clock()) > 0) return
        fundLock.withLock {
            fundIn(epoch, chat.peers.filterNot { wallet.isFunded(it, MarkKind.IN, epoch) }, MarkKind.IN, ownDid = mailbox, group = null)
        }
    }

    private fun drawCatchUp(epoch: String, now: Long): Long {
        val start = PayEpoch.startMillis(epoch)
        val from = now + heldFor(now)
        val spread = when {
            now - start > PayEpoch.EARLY_MS -> minOf(PayEpoch.EARLY_MS, PayEpoch.startMillis(PayEpoch.next(epoch)) - from)
            (state.notBefore(HELD) ?: 0L) >= start -> DAY_MS
            else -> MAILBOX_SPREAD_MS
        }
        return from + random.nextLong(spread.coerceAtLeast(1))
    }

    override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) = fundLock.withLock { wallet.moveMarks(peer, oldOwn, via) }

    // Not under [fundLock]: a delete does not wait for a fund that is on the wire
    override suspend fun forget(dids: Collection<String>) = wallet.forgetMarks(dids)

    override suspend fun forgetMailbox(mailbox: String) = wallet.forgetMarksVia(mailbox)

    /**
     * Called when the link of [mailbox] has just authenticated. First the renewal of the marks that went out on it: they are
     * marked again for the next epoch, on that link and no other, once a due time has passed that was drawn at random in the
     * week before the epoch starts and kept for this mailbox; a link that connects before it waits for its next connect. Then
     * the marks its chat still lacks this month, which may wait and so never hold the renewal back ([markMailboxChat]).
     */
    override suspend fun renewVia(mailbox: String) {
        renewMailbox(mailbox)
        markMailboxChat(mailbox)
    }

    private suspend fun renewMailbox(mailbox: String) {
        val current = funds.sessionEpoch(mailbox) ?: return
        val now = clock()
        val next = PayEpoch.next(current)
        if (next !in PayEpoch.wanted(now) || wallet.tokenCount(next) == 0 || heldFor(now) > 0) return
        if (toRenew(current, next, mailbox).isEmpty()) return
        val notBefore = state.mailboxNotBefore(mailbox, next)
            ?: (PayEpoch.startMillis(next) - PayEpoch.EARLY_MS + random.nextLong(PayEpoch.EARLY_MS)).also { state.setMailboxNotBefore(mailbox, next, it) }
        if (now >= notBefore) renew(current, next, mailbox)
    }

    override suspend fun fund(dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean): FundResult = fundLock.withLock {
        // No mark for an own DID that is none of this device's. A mailbox is ours before its device row is filed
        val own = ownDid?.let { devices.ourDid(it) ?: it.takeIf { did -> funds.isMailbox(did) } }
        fundIn(funds.sessionEpoch(linkOf(own)) ?: PayEpoch.of(clock()), dids, kind, own, group)
    }

    /** The mailbox whose link carries the frames of [ownDid], or null for the main connection. */
    private suspend fun linkOf(ownDid: String?): String? = ownDid?.takeIf { funds.isMailbox(it) }

    /** The newest invites go first when the wallet is short. One made while a connection is down waits for the next. */
    override suspend fun fundInvites(invites: List<OpenInvite>) = fundLock.withLock {
        val current = funds.sessionEpoch() ?: return@withLock
        val now = clock()
        // A mailbox's is marked on its own link, when it is made
        val onMain = invites.filterNot { funds.isMailbox(it.did) }
        val due = if (heldFor(now) > 0) onMain.takeLast(1).filter { now - it.made < INVITE_SHOWN_MS } else onMain
        for (epoch in setOf(current) + PayEpoch.wanted(now)) {
            val missing = due.filter { it.until >= PayEpoch.startMillis(epoch) && !wallet.isFunded(it.did, MarkKind.IN, epoch) }.map { it.did }
            val spare = wallet.countFor(epoch, via = null) - wallet.tokenCount(epoch) / INVITE_RESERVE
            if (missing.isNotEmpty() && spare > 0) fundIn(epoch, missing.takeLast(spare), MarkKind.IN, ownDid = null, group = null, via = FundedMark.INVITE)
        }
    }

    override suspend fun keepInviteMark(did: String) = fundLock.withLock { wallet.keepInviteMark(did) }

    /**
     * Marks [dids] for [kind], each with a token reserved for it first ([PayWallet.reserve]), so a token is only ever sent for
     * one DID at a time, and on one link for good: that of [ownDid] when it is a mailbox, else the main connection. What the
     * mediator says of an item:
     *  - `ok`: the token is spent and the DID marked, in one step;
     *  - `already`: the DID was marked before; the token is not taken and stays with the link that showed it;
     *  - `spent`: the DID counts as marked only when the token had been sent for it before (a lost
     *    answer); a token that is spent on its first send went to someone else, and the DID is asked
     *    for again with a fresh one, once;
     *  - `invalid`: the token is dead;
     *  - anything else (`gone`): the token stays with its link, the DID is not marked.
     * With no word at all the reservation stands, and the token goes out again for that DID on that link only. After a rate
     * limit it stays with its link, and a frame that was never written leaves a token as it was; neither ends a reservation an
     * earlier frame may have used up.
     * [group] says how a DID left without a token is parked, or null to leave it alone.
     */
    private suspend fun fundIn(epoch: String, dids: Collection<String>, kind: MarkKind, ownDid: String?, group: Boolean?, via: String? = null): FundResult {
        val wanted = dids.distinct()
        // The own DID rides on a token left over: it is asked for last, so no peer goes without for it
        val mailbox = linkOf(ownDid)
        var pending = wanted + listOfNotNull(ownDid?.takeIf { it !in wanted && !wallet.isFunded(it, kind, epoch) })
        val funded = HashSet<String>()
        val noToken = HashSet<String>()
        for (round in 0 until FUND_ROUNDS) {
            val reserved = wallet.reserve(epoch, kind, pending, mailbox)
            noToken += pending.filter { did -> reserved.none { it.did == did } }
            val again = ArrayList<String>()
            for (chunk in reserved.chunked(MAX_ITEMS)) {
                val reply = funds.fund(chunk.map { FundItem(it.did, kind, it.bytes) }, mailbox)
                if (reply is FundReply.RateLimited || reply is FundReply.NotSent) {
                    withContext(NonCancellable) {
                        chunk.filterNot { it.retried }.forEach { if (it.shown || reply is FundReply.RateLimited) wallet.keepFor(it.id, mailbox) else wallet.release(it.id) }
                    }
                }
                if (reply !is FundReply.Results || reply.words.size != chunk.size) continue
                chunk.zip(reply.words).forEach { (token, word) ->
                    withContext(NonCancellable) {
                        when {
                            word == "ok" || (word == "spent" && token.retried) -> {
                                wallet.settleFund(token.id, token.did, kind, epoch, spent = true, via = via ?: mailbox)
                                funded += token.did
                            }
                            word == "already" -> {
                                wallet.settleFund(token.id, token.did, kind, epoch, spent = false, via = via ?: mailbox)
                                funded += token.did
                            }
                            word == "spent" -> {
                                wallet.spend(token.id)
                                again += token.did
                            }
                            word == "invalid" -> wallet.spend(token.id)
                            else -> wallet.keepFor(token.id, mailbox)
                        }
                    }
                }
            }
            pending = again
            if (pending.isEmpty()) break
        }
        val unpaid = noToken.filter { it in wanted }.toSet()
        if (group != null) unpaid.forEach { parking.park(it, group) }
        parking.funded(funded)
        val inWanted = funded.filter { it in wanted }.toSet()
        val ownStands = ownDid == null || ownDid in funded || wallet.isFunded(ownDid, kind, epoch)
        return FundResult(inWanted, unpaid, wanted.filter { it !in inWanted && it !in unpaid }.toSet(), ownStands, ownNoToken = !ownStands && ownDid in noToken)
    }

    /**
     * Gives each linked device the tokens it needs of the months in [PayEpoch.wanted], out of the batch this main device
     * holds (protocol 7.7, `tokens`). What a device needs is read from the marks this device has set, as a linked device marks
     * the same chats with DIDs of its own, and never less than [TokenShares.MIN_NEED]; the main device keeps the part its own need
     * asks for. It tops up on every call, by what the device is still owed. A lapsed subscription gives nothing more, so the linked
     * devices run out with the month. The tokens leave the wallet before the item is queued: the queue is durable, and a token
     * given twice would only be refused as spent.
     */
    suspend fun giveToDevices() = giveLock.withLock {
        if (!devices.isMain() || state.lapsed) return@withLock
        val linked = devices.linked()
        if (linked.isEmpty()) return@withLock
        val now = clock()
        for (epoch in PayEpoch.wanted(now)) {
            val need = TokenShares.need(wallet.funded(epoch).filter { it.via != FundedMark.INVITE }.map { it.did }.distinct().size)
            val pool = wallet.freeCount(epoch) + linked.sumOf { state.given(it, epoch) }
            val targets = TokenShares.targets(pool, need, linked.associateWith { need })
            for (device in linked) {
                val count = TokenShares.delta(targets.getValue(device), state.given(device, epoch), wallet.freeCount(epoch))
                if (count == 0) continue
                var taken = 0
                devices.send(device) {
                    val tokens = wallet.takeFree(epoch, count)
                    taken = tokens.size
                    TokenItems.items(epoch, tokens)
                }
                if (taken > 0) state.setGiven(device, epoch, state.given(device, epoch) + taken)
            }
        }
    }

    /**
     * The tokens the main device gave this linked device (`tokens`). Only a linked device takes them, and only for a month
     * it may spend in; they go into the wallet as if issued here, and the chats that waited for a token try again.
     */
    suspend fun take(given: GivenTokens) {
        if (devices.isMain() || given.epoch !in PayEpoch.wanted(clock())) return
        // The first of a month follow a purchase as closely as a batch does
        if (wallet.tokenCount(given.epoch) == 0) holdMarks(clock())
        wallet.addTokens(given.epoch, given.tokens)
        // The status reads the wallet, so a notice that said the tokens ran out is taken back
        tokensChanged()
        catchUp()
        parking.tokensArrived()
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        const val RENEWAL_SPREAD_MS = 6L * 60 * 60 * 1000
        const val RATE_LIMIT_WAIT_MS = 60_000L
        const val RATE_LIMIT_RETRIES = 3
        const val MAX_ITEMS = 64
        const val CATCH_UP_SPREAD_MS = 10L * 60 * 1000
        const val MAILBOX_SPREAD_MS = 60L * 60 * 1000
        const val MONTH_CHECK_MS = 60L * 60 * 1000

        /** The marks nobody waits for start this long after a batch at the earliest, and [RENEWAL_SPREAD_MS] after it at the latest. */
        const val BATCH_HOLD_MIN_MS = 60L * 60 * 1000

        /** An invite made this recently may be on the screen. */
        const val INVITE_SHOWN_MS = 10L * 60 * 1000

        /** The mediator takes 10 `fund` frames a minute; the rest are left to the messages of that minute. */
        const val FRAME_GAP_MS = 10_000L

        /** The tokens the catch-up of the chats leaves for new contacts. */
        const val CHAT_RESERVE = 32
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val MINUTE_MS = 60L * 1000

        /** The part of a month's tokens that invites never take, one in this many: a person who opens the QR screen all day must still be able to write. */
        const val INVITE_RESERVE = 4
        private const val FUND_ROUNDS = 2
        private const val TAG = "PayEngine"
        private const val NOT_ENTITLED = "not_entitled"
        private const val ALREADY_ISSUED = "already_issued"
        private const val RATE_LIMITED = "rate_limited"
        private const val TOO_EARLY = "too_early"
        private const val CODE = "code"
        private const val WAIT = "wait-"
        private const val USED_UP = "used-up-"
        private const val LAPSE_ASKED = "lapse-asked"
        private const val HELD = "marks-held"
    }
}
