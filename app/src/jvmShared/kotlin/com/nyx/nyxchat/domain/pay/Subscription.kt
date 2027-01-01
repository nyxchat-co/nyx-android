package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

enum class Tier { FREE, ACTIVE, ENDED }

/** [FAMILY_MEMBER] is a seat in someone else's family plan, entered as a family code: it has no store purchase and no slots to manage. */
enum class Plan { SOLO, FAMILY, FAMILY_MEMBER, CODE, TRIAL, LIFETIME }

/** The free month of a build that has no store to start one in. [NONE] is every other build, and an account whose offer is gone. */
enum class FreeMonthState { NONE, AVAILABLE, STARTING, USED }

/**
 * The free month of the foss build: a code of the install's own that the issuer is told of once, which then
 * counts as any code does. The build with a store binds [None]. It says whether the month can start, is starting,
 * or is no offer; that it was started is read from the kept row, in every build.
 */
interface FreeMonth {
    suspend fun state(): FreeMonthState

    /** Keeps a code of its own and returns at once: the proof of work and the request go on in the application's scope, over any number of retries. */
    fun start()

    /** Takes up a start that was left unfinished, at a connection: a pending code is sent again. Never waits for the network. */
    fun resume()

    companion object {
        val None = object : FreeMonth {
            override suspend fun state() = FreeMonthState.NONE

            override fun start() = Unit

            override fun resume() = Unit
        }
    }
}

/**
 * What the screens show of the subscription. It drives the interface only and never a send: the
 * mediator's mark alone gates sending. While [enforced] is false nothing of it shows.
 */
data class SubscriptionStatus(
    val enforced: Boolean,
    val tier: Tier,
    val plan: Plan?,
    val autoRenews: Boolean?,
    val tokensLeft: Int,
    /** Play answered and the account holds no subscription there, so it may start one even while tokens are left. Never on a linked device: the main device buys. */
    val canSubscribe: Boolean = false,
    /** The tokens of this device are given to it by the account's main device, which holds the purchase. */
    val isLinked: Boolean = false,
    /** Play holds a subscription of ours that renews and nothing is pending: it may be swapped for another plan. */
    val canChangePlan: Boolean = false,
    /** The month's tokens were issued to this install; a purchase is in a moment before they are. */
    val hasBatch: Boolean = false,
    val freeMonth: FreeMonthState = FreeMonthState.NONE,
    /** How the held purchase bills; null when it is not held or the base plan is not known. */
    val billing: BillingPeriod? = null,
    /** The date row: what the date says, and the day. A null day under [DateLabel.RENEWS_ON] is a renewal with no date to name. */
    val dateLabel: DateLabel? = null,
    val date: LocalDate? = null,
    val daysLeft: Int? = null,
    /** A Play subscription of ours was held on this install before, so buying one again renews it. */
    val boughtBefore: Boolean = false,
    /** The issuer signs no more batches for this month, which has none here, though something is held. */
    val monthUsedUp: Boolean = false,
    /** The day calls and new chats work again, said while something held pays on that day; null otherwise. */
    val monthUsedUpUntil: LocalDate? = null,
    /** A lifetime code is held beside a Play subscription that still renews: the person pays for what they have for good. */
    val lifetimeBeside: Boolean = false,
) {
    /** The free month may be started here: nothing is held, the month was never started, and the main device is the one that starts it. */
    val canStartTrial: Boolean get() = enforced && !isLinked && tier == Tier.FREE && plan == null && freeMonth == FreeMonthState.AVAILABLE

    /** The free month was asked for and its tokens are not in yet. */
    val trialStarting: Boolean get() = enforced && !isLinked && tier == Tier.FREE && freeMonth == FreeMonthState.STARTING

    /** The offer is worth drawing: Play answered that the account holds no plan, or the free month is there to start; nothing else holds it up, and the main device is the one that buys. */
    val wantsOffer: Boolean get() = enforced && tier == Tier.FREE && plan == null && (canSubscribe || canStartTrial)

    /** The setup step is worth drawing. A build that sells shows it to every free main device, even when Play's purchase list did not come: the step then says Play is out of reach and asks again. */
    fun wantsOfferAtSetup(sells: Boolean): Boolean = if (sells) enforced && tier == Tier.FREE && plan == null && !isLinked else wantsOffer

    /**
     * This account is known to be free: nothing is held, no code, no running free month, and payment is enforced. A build that sells
     * knows it only once Play answered; a linked device never knows, since the main device holds the purchase. Says nothing of anyone else.
     */
    fun isKnownFree(sells: Boolean): Boolean = enforced && !isLinked && tier != Tier.ACTIVE && planIsFree && freeMonth != FreeMonthState.STARTING && (canSubscribe || !sells)

    /** A store plan is held and its month is used up: the issuer knows every plan of the group as the same credential, so buying one gives no batch. */
    val sellsNothing: Boolean get() = monthUsedUpUntil != null && managedInPlay

    /** A feature that needs a subscription opens the paywall here. */
    val gated: Boolean get() = enforced && tier != Tier.ACTIVE

    val showsBanner: Boolean get() = enforced && tier == Tier.ENDED

    val showsSettings: Boolean get() = enforced

    /** The purchase ended and the tokens it brought still work until the month does. */
    val endedWithinMonth: Boolean get() = canSubscribe && tier == Tier.ACTIVE && (plan == Plan.SOLO || plan == Plan.FAMILY)

    /** This device holds the Play subscription, or held the one whose tokens it still spends. */
    val managedInPlay: Boolean get() = !isLinked && (plan == Plan.SOLO || plan == Plan.FAMILY)

    /** A kept code the issuer said never ends covers the plan: nothing is left to buy or redeem. */
    val isLifetime: Boolean get() = plan == Plan.LIFETIME && tier == Tier.ACTIVE

    /** The plan is named Free: nothing is paid, or what was has ended. */
    val planIsFree: Boolean get() = tier == Tier.ENDED || plan == null || (plan == Plan.TRIAL && tier != Tier.ACTIVE && !monthUsedUp)

    /** The count matters to nobody until it runs low, and says nothing before the month's tokens are in. */
    val showsTokensLeft: Boolean get() = tier != Tier.FREE && hasBatch && tokensLeft < LOW_TOKENS

    companion object {
        private const val LOW_TOKENS = 100

        val Hidden = SubscriptionStatus(enforced = false, tier = Tier.FREE, plan = null, autoRenews = null, tokensLeft = 0)
    }
}

/**
 * Reads the facts the status is made of and nothing else: the tier is lapsed, then paid, then free. A person
 * who [hadSubscription] and has nothing now is ENDED too: Play expiring or refunding a purchase empties the
 * credentials without the issuer ever saying no. The tokens of the month outlive the purchase, spent or not
 * ([hasBatch]): until the month ends, the plan is the one last bought. A free month that was started is the plan
 * until a code replaces it, and what it was once it is over: it ends on the day the issuer said, whatever tokens of
 * the month are left, and until its first tokens are in it is starting, never free. [holdings] is null while Play
 * cannot be reached, which says nothing about the purchase, so it ends nothing. A linked device reads no store: its
 * tokens come from the main device, and until they do it is free, never ended.
 *
 * With the month used up ([monthUsedUp]) and no batch here, an account that holds something is not ended, and the day the
 * next month starts is said while something held pays then. A Play purchase counts only when Play lists it, and renewing or
 * paid past that day: the issuer says `already_issued` of a Play purchase before it asks Google.
 */
fun subscriptionStatus(
    enforced: Boolean,
    lapsed: Boolean,
    hasBatch: Boolean,
    tokensLeft: Int,
    holdings: List<PlayHolding>?,
    hasCode: Boolean,
    hasFamilyCode: Boolean = false,
    hasLifetime: Boolean = false,
    lastBought: Plan?,
    hadSubscription: Boolean,
    isLinked: Boolean = false,
    freeMonth: FreeMonthState = FreeMonthState.NONE,
    storePaidThrough: LocalDate? = null,
    codePaidThrough: LocalDate? = null,
    choices: List<PlanChoice> = emptyList(),
    lastBasePlan: String? = null,
    monthUsedUp: Boolean = false,
    today: LocalDate = LocalDate.now(ZoneOffset.UTC),
): SubscriptionStatus {
    val held = if (isLinked) null else heldSubscription(holdings.orEmpty())
    val onTrial = !isLinked && held == null && !hasFamilyCode && !hasCode && freeMonth == FreeMonthState.USED
    val trialOver = onTrial && codePaidThrough != null && codePaidThrough <= today
    val holds = held != null || hasCode || hasFamilyCode || onTrial
    val usedUp = monthUsedUp && holds && !lapsed && !trialOver && !isLinked && !hasBatch && tokensLeft == 0
    val tier = when {
        lapsed || trialOver -> Tier.ENDED
        hasBatch || held != null -> Tier.ACTIVE
        isLinked -> Tier.FREE
        hadSubscription && holdings != null && !usedUp -> Tier.ENDED
        else -> Tier.FREE
    }
    val plan = when {
        held != null -> if (PlayProducts.FAMILY in held.products) Plan.FAMILY else Plan.SOLO
        hasCode && hasLifetime -> Plan.LIFETIME
        hasFamilyCode -> Plan.FAMILY_MEMBER
        hasCode -> Plan.CODE
        freeMonth == FreeMonthState.USED -> Plan.TRIAL
        // Play not answering yet at a cold start says nothing of the plan last held
        !isLinked && holdings == null && hadSubscription && lastBought != null -> lastBought
        !hasBatch -> null
        else -> lastBought ?: Plan.SOLO
    }
    val paidThrough = when {
        plan == Plan.CODE || plan == Plan.TRIAL -> codePaidThrough
        plan == Plan.SOLO || plan == Plan.FAMILY -> storePaidThrough
        else -> listOfNotNull(storePaidThrough, codePaidThrough).maxOrNull()
    }
    val lastDay = paidThrough?.minusDays(1)
    // A started month whose first tokens are not in yet, after a restart cut the issue short or before the issuer answered
    val trialPending = onTrial && tier == Tier.FREE && !usedUp
    val nextMonth = YearMonth.from(today).plusMonths(1).atDay(1)
    val usedUpUntil = nextMonth.takeIf { usedUp && paysOn(nextMonth, held, hasCode || onTrial, hasFamilyCode, hasLifetime, storePaidThrough, codePaidThrough, today) }
    val billing = billingPeriodOf(held, choices, lastBasePlan, lastDay, today)
    val renewing = held?.autoRenewing == true
    val (label, date) = when {
        isLinked || plan == Plan.FAMILY_MEMBER || plan == Plan.LIFETIME -> null to null
        // Play out of reach says nothing of whether the purchase still renews
        held == null && holdings == null && (plan == Plan.SOLO || plan == Plan.FAMILY) -> null to null
        tier == Tier.ENDED -> DateLabel.ENDED_ON to lastDay?.takeIf { it < today }
        tier == Tier.FREE -> null to null
        plan == Plan.CODE -> DateLabel.VALID_UNTIL to endingDay(lastDay, hasBatch, today)
        plan == Plan.TRIAL && lastDay != null -> DateLabel.ENDS_ON to lastDay
        renewing -> DateLabel.RENEWS_ON to renewalDay(lastDay, billing, today)
        // A purchase Play no longer holds says nothing through its stored date: a refund ends it today
        else -> DateLabel.ENDS_ON to endingDay(lastDay.takeIf { held != null || plan == Plan.TRIAL }, hasBatch, today)
    }
    return SubscriptionStatus(
        enforced = enforced,
        tier = tier,
        plan = plan,
        autoRenews = held?.autoRenewing,
        tokensLeft = tokensLeft,
        canSubscribe = holdings != null && held == null && !isLinked,
        isLinked = isLinked,
        canChangePlan = held?.autoRenewing == true && holdings.orEmpty().none { it.state == HeldState.PENDING && it.products.any { id -> id in PlayProducts.ALL } },
        hasBatch = hasBatch,
        freeMonth = if (trialPending) FreeMonthState.STARTING else freeMonth,
        billing = billing,
        dateLabel = label,
        date = date,
        // The free month counts its last day as a day left, so its first day says all of it
        daysLeft = if (date != null && label != DateLabel.ENDED_ON) daysLeftTo(if (plan == Plan.TRIAL) date.plusDays(1) else date, today, always = plan == Plan.TRIAL) else null,
        boughtBefore = lastBought != null,
        monthUsedUp = usedUp,
        monthUsedUpUntil = usedUpUntil,
        lifetimeBeside = renewing && hasCode && hasLifetime && tier != Tier.ENDED,
    )
}

/**
 * Whether something held pays on [day], the first of the next month. The dates are the first day not paid. A Play purchase
 * that renews does; one that does not has no end on the phone, so only the issuer's date can say it lasts past [day]. A code
 * with no date does, and so does a family code; a date already past belongs to an earlier code.
 */
private fun paysOn(
    day: LocalDate,
    held: PlayHolding?,
    hasCode: Boolean,
    hasFamilyCode: Boolean,
    hasLifetime: Boolean,
    storePaidThrough: LocalDate?,
    codePaidThrough: LocalDate?,
    today: LocalDate,
): Boolean {
    val storePays = held != null && (held.autoRenewing || (storePaidThrough != null && storePaidThrough > day.plusDays(1)))
    val codePays = hasCode && (hasLifetime || codePaidThrough == null || codePaidThrough <= today || codePaidThrough > day)
    return storePays || codePays || hasFamilyCode
}

/** Where the last `pay.enforce` of the mediator's session is kept between runs, and where the paywall remembers it drew its plans once. */
interface PayUiState {
    /** The enforce flag of the mediator's last session; true until one said otherwise, since no session has answered yet at the end of setup. */
    fun enforced(): Boolean

    fun setEnforced(value: Boolean)

    /** Whether the paywall drew its plans once, under any reason: the setup step and the offer on arrival are met. */
    var offerSeen: Boolean

    /** Whether the status was ACTIVE once on this install: what tells an ended subscription from one never held. */
    var hadSubscription: Boolean

    /** The plan Play last held for this install; null until it held one. */
    var lastBought: Plan?

    /** The base plan of the last purchase this install's own flow made ([basePlanOf]), which Play does not say of a held purchase; null until one. */
    var lastBasePlan: String?

    /** The store had no plans when the person met it, at the setup step or in Settings: once it has them, a banner says so. */
    var storeMissed: Boolean
        get() = false
        set(_) {}
}

/**
 * The banner that the plans are there now, for a person who met the store without them. A check that finds the plans shows it; a tap, its close, or a
 * plan held ends it for good. Only [PayUiState.storeMissed] is kept, so the next check after a restart shows it again until then.
 */
@Singleton
class PlansBack @Inject constructor(private val ui: PayUiState) {
    private val _shown = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = _shown

    fun missed() {
        ui.storeMissed = true
    }

    /** A check found plans for a person whose [status] it is. */
    fun found(status: SubscriptionStatus) {
        if (ui.storeMissed && status.wantsOfferAtSetup(sells = true)) _shown.value = true
    }

    fun close() {
        ui.storeMissed = false
        _shown.value = false
    }
}

/** The `pay.enforce` of the sessions the mediator opens. */
fun interface SessionEnforce {
    fun observe(): Flow<Boolean>
}

/** The facts the engine keeps, as the status reads them. The wallet is only touched when the status is asked for, after the PIN. */
interface SubscriptionFacts {
    suspend fun lapsed(): Boolean

    /** Whether the main device of the account gives this one its tokens. */
    suspend fun isLinked(): Boolean

    /** Whether the wallet holds a batch of the current month, spent or not. */
    suspend fun hasBatch(): Boolean

    /** The tokens of the current month not spent yet. */
    suspend fun tokensLeft(): Int

    /** Whether the issuer would sign no more batches for the current month. */
    suspend fun monthUsedUp(): Boolean

    /** Whether the person redeemed an activation code that is still kept. */
    suspend fun hasCode(): Boolean

    /** Whether the person redeemed a family code, a seat in another's family plan, that is still kept. */
    suspend fun hasFamilyCode(): Boolean

    /** Whether the row of a started free month is kept, which a backup carries to any build. */
    suspend fun hasTrial(): Boolean

    /** Whether a kept code is the one the issuer said never ends. */
    suspend fun hasLifetime(): Boolean

    /** The first day not paid, as the issuer last said it for credentials of [kind]; null while it never did. */
    suspend fun paidThrough(kind: String): LocalDate?

    /** Whether a verified keys document of the current epoch is held, fetching it when it is not. */
    suspend fun keysHeld(): Boolean
}

@Singleton
class ObserveSubscriptionUseCase @Inject constructor(
    private val ui: PayUiState,
    private val session: SessionEnforce,
    private val facts: SubscriptionFacts,
    private val store: PlayStore,
    private val freeMonth: FreeMonth,
) {
    private val refreshes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Re-reads the facts after something the status cannot see changed: a redeemed code, a restore. */
    fun refresh() {
        refreshes.tryEmit(Unit)
    }

    private val enforced: Flow<Boolean> = flow {
        emit(ui.enforced())
        session.observe().collect {
            ui.setEnforced(it)
            emit(it)
        }
    }.distinctUntilChanged()

    /** The status and each change of it. It ends at the lock, which closes the wallet under it; the screens past the PIN collect it again. */
    @OptIn(ExperimentalCoroutinesApi::class)
    operator fun invoke(): Flow<SubscriptionStatus> = enforced.flatMapLatest { on ->
        if (on) merge(refreshes, store.changes).onStart { emit(Unit) }.map { read(withChoices = true) } else flowOf(SubscriptionStatus.Hidden)
    }.catch { failure -> if (!failure.isLockRefusal()) throw failure }

    // Asked before the row is read, so a month that starts in between is never offered again
    private suspend fun freeMonthOf(linked: Boolean): FreeMonthState {
        if (linked) return FreeMonthState.NONE
        val asked = freeMonth.state()
        return if (facts.hasTrial()) FreeMonthState.USED else asked
    }

    /** The status as it is now. */
    suspend fun current(): SubscriptionStatus = if (ui.enforced()) read(withChoices = false) else SubscriptionStatus.Hidden

    /** Whether the paywall may let a purchase start: a verified keys document is held. Only the paywall asks, since it may fetch one. */
    suspend fun canBuy(): Boolean = facts.keysHeld()

    /** Whether this install ever held a subscription bought in Play, so that buying one now renews it. */
    fun boughtBefore(): Boolean = ui.lastBought != null

    /** [withChoices] asks Play for the plans, to name how the purchase bills: only the Settings display wants that, never a gate. */
    private suspend fun read(withChoices: Boolean): SubscriptionStatus {
        val linked = facts.isLinked()
        val holdings = if (linked) null else store.holdings()
        val bought = ui.lastBasePlan
        val choices = if (withChoices && bought != null && heldSubscription(holdings.orEmpty()) != null) store.choices() else emptyList()
        return subscriptionStatus(
            enforced = true,
            lapsed = facts.lapsed(),
            hasBatch = facts.hasBatch(),
            tokensLeft = facts.tokensLeft(),
            holdings = holdings,
            hasCode = facts.hasCode(),
            hasFamilyCode = facts.hasFamilyCode(),
            hasLifetime = facts.hasLifetime(),
            lastBought = ui.lastBought,
            hadSubscription = ui.hadSubscription,
            isLinked = linked,
            freeMonth = freeMonthOf(linked),
            storePaidThrough = facts.paidThrough(PLAY_KIND),
            codePaidThrough = facts.paidThrough(CODE_KIND),
            choices = choices,
            lastBasePlan = bought,
            monthUsedUp = facts.monthUsedUp(),
        ).also {
            if (it.tier == Tier.ACTIVE && !ui.hadSubscription) ui.hadSubscription = true
            if (it.plan != Plan.CODE && it.plan != Plan.FAMILY_MEMBER && it.plan != Plan.TRIAL && it.plan != Plan.LIFETIME && it.plan != null && it.plan != ui.lastBought) ui.lastBought = it.plan
        }
    }
}

/** A request for the paywall that any screen, or the call window, can make; the main navigation opens it. A request waits until the main window takes it. */
@Singleton
class PaywallRequests @Inject constructor() {
    private val _pending = MutableStateFlow<PaywallReason?>(null)
    val pending: StateFlow<PaywallReason?> = _pending

    fun open(reason: PaywallReason) {
        _pending.value = reason
    }

    fun taken(reason: PaywallReason) {
        _pending.compareAndSet(reason, null)
    }
}

/** The gate of the features a subscription is for: it opens the paywall and says so, or lets the feature through. */
interface PaywallGate {
    /** True when the paywall was opened instead; false when the feature may go on. */
    suspend fun blocks(reason: PaywallReason): Boolean

    /**
     * Whether setup ends on the subscription step: not for an account that wants no offer, so a subscriber never sees it, and
     * still when the status is slow. The account is on the phone by now, so it never throws: a failed read ends on Home.
     */
    suspend fun offersAtSetupEnd(): Boolean

    /** Lets Play's billing service connect while the person is still on a setup screen, so [offersAtSetupEnd] is usually ready at once. */
    suspend fun warmUp()

    /** Opens the paywall at an arrival at Home, once its plans were never drawn: the account wants an offer and the store has plans to show. True when it opened. */
    suspend fun offerOnArrival(): Boolean

    companion object {
        /** A build or a test with no subscription: every feature goes on. */
        val Open = object : PaywallGate {
            override suspend fun blocks(reason: PaywallReason) = false

            override suspend fun offerOnArrival() = false

            override suspend fun offersAtSetupEnd() = false

            override suspend fun warmUp() = Unit
        }
    }
}

@Singleton
class SubscriptionGate @Inject constructor(
    private val status: ObserveSubscriptionUseCase,
    private val ui: PayUiState,
    private val requests: PaywallRequests,
    private val store: PlayStore,
    private val freeMonth: FreeMonth,
    private val plansBack: PlansBack = PlansBack(ui),
) : PaywallGate {
    override suspend fun blocks(reason: PaywallReason): Boolean {
        // What asks runs on a screen; the lock, or a damaged database, ends it here
        val gated = unlessLocked(null) { status.current().gated } ?: return true
        if (gated) requests.open(reason)
        return gated
    }

    override suspend fun offersAtSetupEnd(): Boolean {
        // A slow status read must not flash an empty paywall where there is nothing to offer
        if (!store.sells && freeMonth === FreeMonth.None) return false
        return try {
            withTimeoutOrNull(SETUP_STATUS_MS) { status.current() }?.wantsOfferAtSetup(store.sells) ?: true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The status was not read at the end of setup: ${e.javaClass.simpleName}")
            false
        }
    }

    // Reads the store only: the wallet and the database are not open yet while setup runs
    override suspend fun warmUp() {
        store.holdings()
    }

    override suspend fun offerOnArrival(): Boolean {
        if (ui.storeMissed) {
            val now = status.current()
            if (now.isLinked || now.tier == Tier.ACTIVE) {
                plansBack.close()
            } else if (now.wantsOfferAtSetup(store.sells) && store.choices().isNotEmpty()) {
                plansBack.found(now)
            }
            // The banner leads to the plans; no paywall opens over Home
            return false
        }
        if (ui.offerSeen) return false
        val now = status.current()
        if (!now.wantsOffer) return false
        // No plans and no free month, no paywall: it would open empty. The next arrival tries again
        if (!now.canStartTrial && store.choices().isEmpty()) return false
        requests.open(PaywallReason.ARRIVAL)
        return true
    }
}

private const val TAG = "SubscriptionGate"
private const val SETUP_STATUS_MS = 3_000L

/** Where the codes the person entered are kept. */
interface CodeStore {
    suspend fun put(kind: String, code: String)

    suspend fun drop(kind: String, code: String)

    /** Whether a code of [kind] is kept. */
    suspend fun has(kind: String): Boolean
}

enum class IssueResult { ISSUED, REFUSED, ALREADY_ISSUED, NOT_YET, UNKNOWN }

/** Lets the engine issue now: a purchase or a code is new. [IssueResult.REFUSED] says the issuer found no credential of the person entitled; [IssueResult.UNKNOWN], that nothing was learned. */
fun interface IssueNow {
    suspend fun now(): IssueResult
}

/** Shows one credential of the person to the issuer and says what it said of that credential alone. */
fun interface IssueCode {
    suspend fun issue(kind: String, code: String): IssueResult
}

enum class RedeemResult { EMPTY, ACCEPTED, REFUSED, ALREADY_ISSUED, NOT_YET, UNKNOWN }

/**
 * An activation code or a family code the person typed: trimmed and nothing else, since a code is case sensitive;
 * stored; and shown to the issuer alone at once, so the answer is about this code and not about the month. A linked device has no purchase to add a code to and stores nothing. A code the issuer refuses is dropped again, so a typing mistake
 * does not stay among the credentials that every renewal tries. A lock that lands before the code is stored answers
 * [RedeemResult.EMPTY], as nothing was kept; one that lands after it [RedeemResult.UNKNOWN], and the engine tries the code again.
 */
class RedeemCodeUseCase @Inject constructor(
    private val codes: CodeStore,
    private val issue: IssueCode,
    private val status: ObserveSubscriptionUseCase,
    private val devices: PayDevices,
) {
    suspend operator fun invoke(raw: String): RedeemResult {
        val code = raw.trim()
        if (code.isEmpty()) return RedeemResult.EMPTY
        val kept = unlessLocked(false) {
            if (!devices.isMain()) return RedeemResult.REFUSED
            codes.put(KIND, code)
            true
        }
        if (!kept) return RedeemResult.EMPTY
        val result = unlessLocked(RedeemResult.UNKNOWN) { show(code) }
        status.refresh()
        return result
    }

    private suspend fun show(code: String): RedeemResult = when (issue.issue(KIND, code)) {
        IssueResult.ISSUED -> RedeemResult.ACCEPTED
        IssueResult.UNKNOWN -> RedeemResult.UNKNOWN
        IssueResult.ALREADY_ISSUED -> RedeemResult.ALREADY_ISSUED
        IssueResult.NOT_YET -> RedeemResult.NOT_YET
        IssueResult.REFUSED -> {
            codes.drop(KIND, code)
            RedeemResult.REFUSED
        }
    }

    companion object {
        const val KIND = "code"
    }
}
