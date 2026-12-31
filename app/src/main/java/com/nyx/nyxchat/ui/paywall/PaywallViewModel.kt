package com.nyx.nyxchat.ui.paywall

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.HeldState
import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlansBack
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.PurchaseOutcome
import com.nyx.nyxchat.domain.pay.RestoreResult
import com.nyx.nyxchat.domain.pay.SubscriptionStatus
import com.nyx.nyxchat.domain.pay.Tier
import com.nyx.nyxchat.domain.pay.choicesToChange
import com.nyx.nyxchat.domain.pay.heldSubscription
import com.nyx.nyxchat.domain.pay.subscribedBefore
import com.nyx.nyxchat.ui.Destinations
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import javax.inject.Inject

enum class PaywallNotice { PLAY_UNAVAILABLE, PENDING, NOTHING_TO_RESTORE, ALREADY_THIS_PLAN, FAILED }

data class PaywallUiState(
    val reason: PaywallReason = PaywallReason.SETTINGS,
    val loading: Boolean = true,
    val choices: List<PlanChoice> = emptyList(),
    val selectedIndex: Int = 0,
    val canBuy: Boolean = false,
    val busy: Boolean = false,
    /** A line that stays on the screen while it is true. */
    val notice: PaywallNotice? = null,
    /** What came of the person's last tap, said in a sheet over the screen so that nothing on it moves. */
    val answer: PaywallNotice? = null,
    val boughtBefore: Boolean = false,
    /** The main device buys; a linked one is told so and offered nothing. */
    val linked: Boolean = false,
    /** A purchase waits for the store to confirm it: buying again would double it. */
    val pending: Boolean = false,
    /** False in a build with no store: the screen offers a code and nothing else. */
    val sells: Boolean = true,
    /** The free month is there to start. */
    val canStartTrial: Boolean = false,
    /** The free month was asked for and its tokens are not in yet. */
    val trialStarting: Boolean = false,
    /** The day calls and new chats work again, while this month's activations are used up. */
    val usedUpUntil: LocalDate? = null,
    /** A store plan is held and its month is used up: buying another would give nothing. */
    val sellsNothing: Boolean = false,
) {
    /** Said in the place of the reason, which names a subscription this person has. Change plan keeps its own. */
    val usedUpLine: LocalDate? get() = usedUpUntil.takeIf { reason != PaywallReason.CHANGE }

    /** "You both use Nyx for free" is not true of a person who is told the month is used up. */
    val showsContactNote: Boolean get() = !linked && reason == PaywallReason.FIRST_CONTACT && usedUpLine == null

    private val offersNone: Boolean get() = sellsNothing && reason != PaywallReason.CHANGE

    /** The plans on the screen. */
    val offered: List<PlanChoice> get() = if (offersNone) emptyList() else choices

    /** With nothing for sale, Play being out of reach is not worth a word. */
    val shownNotice: PaywallNotice? get() = notice.takeUnless { it == PaywallNotice.PLAY_UNAVAILABLE && offersNone }

    /** The plan the buy button buys: the first one, the yearly plan, until another row is picked. */
    val selected: PlanChoice? get() = offered.getOrNull(selectedIndex)

    /** The setup step with Play out of reach: a modal over the screen says so. Only the plans arriving or Continue close it. */
    val storeUnavailableModal: Boolean get() = reason == PaywallReason.SETUP && shownNotice == PaywallNotice.PLAY_UNAVAILABLE && choices.isEmpty() && !linked && !loading

    /** Play out of reach on the screen opened after setup: a card at the top says so while Play is asked again. */
    val storeUnavailableCard: Boolean get() = reason != PaywallReason.SETUP && shownNotice == PaywallNotice.PLAY_UNAVAILABLE && choices.isEmpty() && !linked && !loading
}

/** The paywall: the store's own plans and prices, and the buying. Nothing is granted here; the purchase lets the engine issue and the issuer asks Play. */
@HiltViewModel
class PaywallViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val store: PlayStore,
    private val status: ObserveSubscriptionUseCase,
    private val ui: PayUiState,
    private val freeMonth: FreeMonth,
    private val plansBack: PlansBack = PlansBack(ui),
) : ViewModel() {
    private val reason = reasonOf(savedState.get<String>(ARG_REASON))
    private val _state = MutableStateFlow(PaywallUiState(reason = reason, sells = store.sells))
    val state: StateFlow<PaywallUiState> = _state.asStateFlow()

    // A channel, not a shared flow: the answer may come before the screen collects, and it must reach it once
    private val _done = Channel<Unit>(Channel.CONFLATED)

    /** Emits when the paywall has nothing more to offer: the account holds a subscription, or the step finds nothing to show. */
    val done: Flow<Unit> = _done.receiveAsFlow()

    private val firstStatus = CompletableDeferred<SubscriptionStatus>()
    private var latest: SubscriptionStatus? = null
    private var left = false

    /** The purchases held before the change this screen started, until the new one arrives; null while none is under way. */
    private var heldBefore: Set<String>? = null
    private val running = mutableListOf<Job>()

    init {
        running += viewModelScope.launch { watchStatus() }
        running += viewModelScope.launch { load() }
        running += viewModelScope.launch { retryKeys() }
        running += viewModelScope.launch {
            store.changes.collect {
                refreshPending()
                changeArrived()
            }
        }
        viewModelScope.launch { refreshPending() }
    }

    private fun offersOnly() = reason == PaywallReason.SETUP || reason == PaywallReason.ARRIVAL

    /** Nothing may act once the person chose to go on without a plan: a late answer must not navigate a second time. */
    private fun leave() {
        if (left) return
        left = true
        _done.trySend(Unit)
    }

    /** The person pressed Continue free: stops everything that could still leave or draw. */
    fun continueFree() {
        // Marked at once, plans drawn or not: otherwise the arrival offer opens over Home a moment later.
        // Play out of reach offered nothing, so Home offers the plans once it answers
        // Play out of reach offered nothing: the banner says so once Play has the plans
        if (_state.value.notice != PaywallNotice.PLAY_UNAVAILABLE) ui.offerSeen = true else plansBack.missed()
        left = true
        running.forEach { it.cancel() }
    }

    /** The person pressed Start free month: the month goes on without this screen, which leaves as it does for Continue free. */
    fun startFreeMonth() {
        ui.offerSeen = true
        left = true
        running.forEach { it.cancel() }
        freeMonth.start()
    }

    private suspend fun watchStatus() {
        // A person whose purchase ended still has the month's tokens and comes here to subscribe again
        var endedPurchase: Boolean? = null
        status().collect { now ->
            val active = now.enforced && now.tier == Tier.ACTIVE
            // A restore forgets the used up month before the issuer has answered it again: a store plan's line stays until
            // a batch or that answer is there
            val shown = _state.value
            val unanswered = shown.sellsNothing && active && now.managedInPlay && !now.hasBatch && !now.monthUsedUp
            val usedUpUntil = if (unanswered) shown.usedUpUntil else now.monthUsedUpUntil
            // Before the load hears of the status: it draws by these
            _state.update { it.copy(usedUpUntil = usedUpUntil, sellsNothing = unanswered || now.sellsNothing) }
            firstStatus.complete(now)
            latest = now
            if (now.tier == Tier.ACTIVE || now.isLinked) plansBack.close()
            val stays = (endedPurchase ?: (active && now.canSubscribe).also { endedPurchase = it }) && now.canSubscribe
            // The mediator said it does not enforce while the step was up: there is nothing to offer. With the month used up
            // this screen is what says why a call or a chat is refused, so a plan held does not close it
            if ((reason != PaywallReason.CHANGE && active && !stays && usedUpUntil == null) || (offersOnly() && !now.enforced)) leave()
            // A status that comes late, such as a linked device's, closes the step it has nothing for
            if (reason == PaywallReason.SETUP && !now.wantsOfferAtSetup(store.sells)) leave()
            _state.update { it.copy(linked = now.isLinked, canStartTrial = now.canStartTrial, trialStarting = now.trialStarting) }
            if (!now.isLinked) refreshCanBuy()
        }
    }

    /** One bound for the status and the plans together; a screen that cannot draw plans in time does not hold the person up. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun load() = coroutineScope {
        val plans = async { store.choices() }
        val loaded = withTimeoutOrNull(LOAD_MS) { firstStatus.await() to plans.await() }
        val first = loaded?.first ?: firstStatus.takeIf { it.isCompleted }?.getCompleted()
        val offered = loaded?.second ?: plans.takeIf { it.isCompleted }?.getCompleted().orEmpty()
        plans.cancel()
        val choices = if (reason == PaywallReason.CHANGE) changeable(first, offered) ?: return@coroutineScope leave() else offered
        val noOffer = first != null &&
            when (reason) {
                PaywallReason.SETUP -> !first.wantsOfferAtSetup(store.sells)
                PaywallReason.ARRIVAL -> !first.wantsOffer
                else -> false
            }
        // A build with no store has only the free month to offer; Play out of reach is said so and asked again
        val nothingSold = reason == PaywallReason.SETUP && !store.sells && first?.canStartTrial != true
        if (noOffer || nothingSold) {
            leave()
            return@coroutineScope
        }
        val linked = first?.isLinked == true
        if ((choices.isNotEmpty() || first?.canStartTrial == true) && !linked && reason != PaywallReason.CHANGE) ui.offerSeen = true
        _state.update { it.copy(loading = false, choices = choices, boughtBefore = status.boughtBefore() || subscribedBefore(choices), notice = if (choices.isEmpty() && store.sells) PaywallNotice.PLAY_UNAVAILABLE else it.notice) }
        if (_state.value.storeUnavailableCard) plansBack.missed()
        if (choices.isNotEmpty() && first != null) plansBack.found(first)
        if (choices.isEmpty() && store.sells && !linked && reason != PaywallReason.CHANGE) retryChoices()
    }

    /**
     * Play told no plans, or not in time: it is asked again while the screen shows, and the plans are drawn once they come.
     * Each try has the bound of the first load, so a call that hangs does not stop the later ones. A linked device buys nothing, so the asking ends there.
     */
    private suspend fun retryChoices() {
        while (true) {
            delay(CHOICES_RETRY_MS)
            // The view model outlives a screen sent to the back stack; Play is not asked while nothing shows
            _state.subscriptionCount.first { it > 0 }
            if (stopRetryWhenLinked()) return
            val choices = withTimeoutOrNull(LOAD_MS) { store.choices() }.orEmpty()
            if (stopRetryWhenLinked()) return
            if (choices.isEmpty()) continue
            ui.offerSeen = true
            latest?.let(plansBack::found)
            _state.update { it.copy(choices = choices, boughtBefore = status.boughtBefore() || subscribedBefore(choices), notice = it.notice.takeIf { n -> n != PaywallNotice.PLAY_UNAVAILABLE }) }
            return
        }
    }

    private fun stopRetryWhenLinked(): Boolean {
        if (!_state.value.linked) return false
        _state.update { it.copy(notice = it.notice.takeIf { n -> n != PaywallNotice.PLAY_UNAVAILABLE }) }
        return true
    }

    /** The plans that replace the one Play holds, or null when there is nothing to change: the purchase ended, is pending, or this is a linked device. */
    private suspend fun changeable(first: SubscriptionStatus?, offered: List<PlanChoice>): List<PlanChoice>? {
        if (first?.canChangePlan != true) return null
        val held = heldSubscription(store.holdings().orEmpty()) ?: return null
        return choicesToChange(offered, held, ui.lastBasePlan)
    }

    /** A plan change is over once Play holds a purchase it did not hold before. A flow the person cancelled in Play's own sheet sends nothing. */
    private suspend fun changeArrived() {
        val before = heldBefore ?: return
        val held = heldSubscription(store.holdings().orEmpty()) ?: return
        if (held.token in before) return
        heldBefore = null
        leave()
    }

    /** The keys document may not have been fetched yet, over Tor for one; a tap on the buy button waits for it. */
    private suspend fun retryKeys() {
        while (!_state.value.canBuy && !_state.value.linked) {
            delay(KEYS_RETRY_MS)
            refreshCanBuy()
        }
    }

    private suspend fun refreshCanBuy() {
        val can = status.canBuy()
        _state.update { it.copy(canBuy = can) }
    }

    private suspend fun refreshPending() {
        val pending = store.holdings().orEmpty().any { it.state == HeldState.PENDING }
        _state.update { it.copy(pending = pending, notice = if (pending) PaywallNotice.PENDING else it.notice.takeIf { n -> n != PaywallNotice.PENDING }) }
    }

    fun select(choice: PlanChoice) {
        _state.update { state -> state.copy(selectedIndex = state.choices.indexOf(choice).coerceAtLeast(0)) }
    }

    fun buy(activity: Activity) {
        val choice = _state.value.selected ?: return
        if (_state.value.busy || _state.value.pending) return
        _state.update { it.copy(busy = true) }
        running += viewModelScope.launch {
            // Without the keys document a paid month could not be issued; the tap waits for it rather than the button
            if (withTimeoutOrNull(KEYS_WAIT_MS) { _state.first { it.canBuy } } == null) {
                _state.update { it.copy(busy = false, answer = PaywallNotice.FAILED) }
                return@launch
            }
            val change = reason == PaywallReason.CHANGE
            if (change) heldBefore = store.holdings().orEmpty().map { it.token }.toSet()
            val outcome = store.purchase(activity, choice, replace = change)
            if (outcome != PurchaseOutcome.STARTED) heldBefore = null
            // Play holds one this screen did not know of: the status reads it, and the screen closes
            if (outcome == PurchaseOutcome.ALREADY_OWNED) status.refresh()
            val answer = when (outcome) {
                PurchaseOutcome.UNAVAILABLE -> PaywallNotice.PLAY_UNAVAILABLE
                PurchaseOutcome.ALREADY_OWNED -> PaywallNotice.ALREADY_THIS_PLAN
                else -> null
            }
            _state.update { it.copy(busy = false, answer = answer) }
        }
    }

    fun restore() {
        heldBefore = null
        viewModelScope.launch {
            val answer = when (store.restore()) {
                RestoreResult.RESTORED -> null
                RestoreResult.NOTHING -> PaywallNotice.NOTHING_TO_RESTORE
                RestoreResult.UNREACHABLE -> PaywallNotice.PLAY_UNAVAILABLE
            }
            _state.update { it.copy(answer = answer) }
            status.refresh()
        }
    }

    fun dismissAnswer() {
        _state.update { it.copy(answer = null) }
    }

    companion object {
        const val ARG_REASON = Destinations.PAYWALL_REASON_ARG
        const val LOAD_MS = 8_000L
        const val KEYS_RETRY_MS = 5_000L
        const val CHOICES_RETRY_MS = 10_000L
        const val KEYS_WAIT_MS = 170_000L

        fun reasonOf(name: String?): PaywallReason = PaywallReason.entries.firstOrNull { it.name == name } ?: PaywallReason.SETTINGS
    }
}
