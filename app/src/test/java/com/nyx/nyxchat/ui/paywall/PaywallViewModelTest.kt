package com.nyx.nyxchat.ui.paywall

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.domain.pay.FakeFacts
import com.nyx.nyxchat.domain.pay.FakeFreeMonth
import com.nyx.nyxchat.domain.pay.FakePlayStore
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.FreeMonthState
import com.nyx.nyxchat.domain.pay.HeldState
import com.nyx.nyxchat.domain.pay.OfferPhase
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayProducts
import com.nyx.nyxchat.domain.pay.PurchaseOutcome
import com.nyx.nyxchat.domain.pay.StoreOffer
import com.nyx.nyxchat.domain.pay.basePlanOf
import com.nyx.nyxchat.domain.pay.held
import com.nyx.nyxchat.domain.pay.planChoices
import com.nyx.nyxchat.domain.pay.subscriptionUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class PaywallViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val yearly = PlanChoice(PlayProducts.SOLO, "yearly", "token-y", "24.99", "P1Y", freeTrial = true)
    private val monthly = PlanChoice(PlayProducts.SOLO, "monthly", "token-m", "2.99", "P1M", freeTrial = false)

    private open class RecordingStore(private val plans: List<PlanChoice>, sells: Boolean = true) : FakePlayStore(sells = sells) {
        val bought = mutableListOf<PlanChoice>()
        val replaced = mutableListOf<Boolean>()
        var outcome = PurchaseOutcome.STARTED
        override suspend fun choices() = plans
        override suspend fun purchase(activity: Activity, choice: PlanChoice, replace: Boolean): PurchaseOutcome {
            bought += choice
            replaced += replace
            return outcome
        }
    }

    private fun viewModel(store: RecordingStore) = PaywallViewModel(SavedStateHandle(), store, subscriptionUseCase(FakeUiState(), FakeFacts(), store), FakeUiState(), FreeMonth.None)

    private class Setup(
        val store: RecordingStore,
        val ui: FakeUiState = FakeUiState(enforcedNow = true),
        val facts: FakeFacts = FakeFacts(),
        reason: PaywallReason = PaywallReason.SETUP,
        val month: FakeFreeMonth = FakeFreeMonth(FreeMonthState.NONE),
    ) {
        val vm = PaywallViewModel(SavedStateHandle(mapOf(PaywallViewModel.ARG_REASON to reason.name)), store, subscriptionUseCase(ui, facts, store, month), ui, month)
        var left = 0
    }

    /** Collects the state as the screen does: Play is asked again only while it is collected. */
    private fun kotlinx.coroutines.test.TestScope.watching(setup: Setup) = setup.also {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { it.vm.done.collect { _ -> it.left++ } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { it.vm.state.collect {} }
    }

    @Test
    fun `the first plan is selected and the buy button buys the picked plan`() = runTest {
        val store = RecordingStore(listOf(yearly, monthly))
        val vm = viewModel(store)
        assertEquals(yearly, vm.state.value.selected)

        vm.select(monthly)
        vm.buy(mock<Activity>())

        assertEquals(listOf(monthly), store.bought)
    }

    @Test
    fun `the yearly plan is listed and selected first whatever order the store lists`() = runTest {
        val phase = { period: String -> listOf(OfferPhase("EUR 1", period, 1_000_000)) }
        val offers = listOf(
            StoreOffer(PlayProducts.FAMILY, "monthly", null, "fm", phase("P1M")),
            StoreOffer(PlayProducts.SOLO, "monthly", null, "sm", phase("P1M")),
            StoreOffer(PlayProducts.SOLO, "yearly", null, "sy", phase("P1Y")),
        )
        val vm = viewModel(RecordingStore(planChoices(offers)))

        assertEquals("yearly", vm.state.value.selected!!.basePlanId)
        assertEquals(listOf("sy", "sm", "fm"), vm.state.value.choices.map { it.offerToken })
    }

    @Test
    fun `the trial wording follows the selected plan`() = runTest {
        val vm = viewModel(RecordingStore(listOf(yearly, monthly)))
        assertTrue(vm.state.value.selected!!.freeTrial)

        vm.select(monthly)

        assertFalse(vm.state.value.selected!!.freeTrial)
    }

    @Test
    fun `a paywall opened after the purchase ended stays until Play holds one again`() = runTest {
        val store = RecordingStore(listOf(yearly))
        val ui = FakeUiState(enforcedNow = true, hadSubscription = true).apply { lastBought = Plan.SOLO }
        val status = subscriptionUseCase(ui, FakeFacts(tokens = 5), store)
        val vm = PaywallViewModel(SavedStateHandle(), store, status, ui, FreeMonth.None)
        var closed = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.done.collect { closed++ } }

        status.refresh()
        assertEquals(0, closed)
        assertTrue(vm.state.value.boughtBefore)

        store.held = listOf(held(PlayProducts.SOLO))
        status.refresh()
        assertEquals(1, closed)
    }

    @Test
    fun `a new install knows an old subscriber by the free month Play no longer lists`() = runTest {
        assertTrue(viewModel(RecordingStore(listOf(monthly))).state.value.boughtBefore)
        assertFalse(viewModel(RecordingStore(listOf(yearly, monthly))).state.value.boughtBefore)
    }

    @Test
    fun `a build with no store shows no plans and no Play notice, only what a code can do`() = runTest {
        val vm = viewModel(RecordingStore(emptyList(), sells = false))

        assertFalse(vm.state.value.sells)
        assertNull(vm.state.value.notice)
        assertTrue(viewModel(RecordingStore(emptyList())).state.value.sells)
        assertEquals(PaywallNotice.PLAY_UNAVAILABLE, viewModel(RecordingStore(emptyList())).state.value.notice)
    }

    @Test
    fun `a used up month keeps the paywall open with its line, and sells no second plan to a store plan holder`() = runTest {
        data class Case(val name: String, val reason: PaywallReason, val held: Boolean, val line: Boolean, val offered: Int, val contactNote: Boolean)
        listOf(
            Case("a store plan", PaywallReason.FIRST_CONTACT, held = true, line = true, offered = 0, contactNote = false),
            Case("a code holder may buy one", PaywallReason.FIRST_CONTACT, held = false, line = true, offered = 2, contactNote = false),
            Case("change plan stays as it was", PaywallReason.CHANGE, held = true, line = false, offered = 1, contactNote = false),
        ).forEach { case ->
            val store = RecordingStore(listOf(yearly, monthly)).apply { if (case.held) held = listOf(held(PlayProducts.SOLO)) }
            val ui = FakeUiState(enforcedNow = true).apply { if (case.held) lastBasePlan = basePlanOf(PlayProducts.SOLO, "yearly", "token-nyx") }
            val facts = FakeFacts().apply {
                usedUp = true
                code = !case.held
            }
            val setup = watching(Setup(store, ui, facts, case.reason))

            assertEquals(case.name, 0, setup.left)
            assertEquals(case.name, case.line, setup.vm.state.value.usedUpLine != null)
            assertEquals(case.name, case.offered, setup.vm.state.value.offered.size)
            assertEquals(case.name, case.contactNote, setup.vm.state.value.showsContactNote)
        }
    }

    @Test
    fun `a used up month says nothing of Play being out of reach, and the paywall leaves once the month's tokens are in`() = runTest {
        val store = RecordingStore(emptyList()).apply { held = listOf(held(PlayProducts.SOLO)) }
        val facts = FakeFacts().apply { usedUp = true }
        val status = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, store)
        val vm = PaywallViewModel(SavedStateHandle(mapOf(PaywallViewModel.ARG_REASON to PaywallReason.CALL.name)), store, status, FakeUiState(), FreeMonth.None)
        var left = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.done.collect { left++ } }

        assertNull(vm.state.value.shownNotice)
        assertFalse(vm.state.value.storeUnavailableCard)
        assertEquals(0, left)

        facts.batch = true
        status.refresh()
        assertEquals(1, left)
    }

    @Test
    fun `a restore keeps the used up paywall open until the issuer answers, and a batch closes it`() = runTest {
        val store = RecordingStore(listOf(yearly)).apply { held = listOf(held(PlayProducts.SOLO)) }
        val facts = FakeFacts().apply { usedUp = true }
        val status = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, store)
        val vm = PaywallViewModel(SavedStateHandle(mapOf(PaywallViewModel.ARG_REASON to PaywallReason.CALL.name)), store, status, FakeUiState(), FreeMonth.None)
        var left = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.done.collect { left++ } }

        // The restore forgets the month, and the screen reads the status before the issuer has said anything
        facts.usedUp = false
        vm.restore()

        assertEquals(0, left)
        assertEquals(LocalDate.now(ZoneOffset.UTC).plusMonths(1).withDayOfMonth(1), vm.state.value.usedUpLine)
        assertTrue(vm.state.value.offered.isEmpty())

        facts.batch = true
        status.refresh()
        assertEquals(1, left)
    }

    @Test
    fun `a code holder who buys a plan in a used up month gets out`() = runTest {
        val store = RecordingStore(listOf(yearly))
        val facts = FakeFacts().apply {
            usedUp = true
            code = true
        }
        val status = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, store)
        val vm = PaywallViewModel(SavedStateHandle(mapOf(PaywallViewModel.ARG_REASON to PaywallReason.CALL.name)), store, status, FakeUiState(), FreeMonth.None)
        var left = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.done.collect { left++ } }

        store.held = listOf(held(PlayProducts.SOLO))
        facts.usedUp = false
        status.refresh()

        assertEquals(1, left)
    }

    @Test
    fun `a restore that finds nothing says so`() = runTest {
        val vm = viewModel(RecordingStore(listOf(yearly)))

        vm.restore()

        assertEquals(PaywallNotice.NOTHING_TO_RESTORE, vm.state.value.answer)
        assertNull(vm.state.value.notice)

        vm.dismissAnswer()
        assertNull(vm.state.value.answer)
    }

    @Test
    fun `the setup step stays while Play is out of reach and draws the plans once Play answers`() = runTest {
        val store = object : RecordingStore(listOf(yearly)) {
            var asked = 0
            override suspend fun choices(): List<PlanChoice> {
                if (asked++ == 0) delay(Long.MAX_VALUE)
                return super.choices()
            }
        }
        val setup = watching(Setup(store))

        advanceTimeBy(PaywallViewModel.LOAD_MS + 1)
        assertEquals(PaywallNotice.PLAY_UNAVAILABLE, setup.vm.state.value.notice)
        assertTrue(setup.vm.state.value.storeUnavailableModal)
        assertFalse(setup.ui.offerSeen)

        advanceTimeBy(PaywallViewModel.CHOICES_RETRY_MS + 1)
        assertEquals(listOf(yearly), setup.vm.state.value.choices)
        assertNull(setup.vm.state.value.notice)
        assertFalse(setup.vm.state.value.storeUnavailableModal)
        assertTrue(setup.ui.offerSeen)
        assertEquals(0, setup.left)
    }

    @Test
    fun `the setup step stays with the modal when Play's purchase list did not come`() = runTest {
        val setup = watching(Setup(RecordingStore(emptyList()).apply { held = null }))

        assertEquals(0, setup.left)
        assertTrue(setup.vm.state.value.storeUnavailableModal)
    }

    @Test
    fun `Continue with Play out of reach leaves the offer for Home and stops asking Play`() = runTest {
        val store = object : RecordingStore(emptyList()) {
            var asked = 0
            override suspend fun choices(): List<PlanChoice> {
                asked++
                return super.choices()
            }
        }
        val setup = watching(Setup(store))

        setup.vm.continueFree()
        val asked = store.asked
        advanceTimeBy(2 * PaywallViewModel.CHOICES_RETRY_MS)

        assertEquals(asked, store.asked)
        assertFalse(setup.ui.offerSeen)
        assertTrue(setup.ui.storeMissed)
        assertEquals(0, setup.left)
    }

    @Test
    fun `Settings says Play is out of reach in a card, with no modal, until Play sends the plans`() = runTest {
        val store = object : RecordingStore(listOf(yearly)) {
            var asked = 0
            override suspend fun choices(): List<PlanChoice> = if (asked++ == 0) emptyList() else super.choices()
        }
        val settings = watching(Setup(store, reason = PaywallReason.SETTINGS))

        assertTrue(settings.vm.state.value.storeUnavailableCard)
        assertFalse(settings.vm.state.value.storeUnavailableModal)
        assertTrue(settings.ui.storeMissed)

        advanceTimeBy(PaywallViewModel.CHOICES_RETRY_MS + 1)
        assertEquals(listOf(yearly), settings.vm.state.value.choices)
        assertFalse(settings.vm.state.value.storeUnavailableCard)
    }

    @Test
    fun `Continue free marks the offer seen even while the plans are still loading`() = runTest {
        val store = object : RecordingStore(listOf(yearly)) {
            override suspend fun choices(): List<PlanChoice> {
                delay(Long.MAX_VALUE)
                return emptyList()
            }
        }
        val setup = watching(Setup(store))

        setup.vm.continueFree()
        advanceTimeBy(PaywallViewModel.LOAD_MS + 1)

        assertTrue(setup.ui.offerSeen)
        assertEquals(0, setup.left)
    }

    @Test
    fun `the setup step leaves from the loading state when the store already holds a plan`() = runTest {
        val store = RecordingStore(listOf(yearly)).apply { held = listOf(held(PlayProducts.SOLO)) }

        val setup = watching(Setup(store))

        assertEquals(1, setup.left)
        assertFalse(setup.ui.offerSeen)
    }

    @Test
    fun `drawing the plans sets the flag, and a linked device draws none`() = runTest {
        val drawn = watching(Setup(RecordingStore(listOf(yearly))))
        val linked = watching(Setup(RecordingStore(listOf(yearly)), ui = FakeUiState(enforcedNow = true), facts = FakeFacts(linked = true)))

        assertTrue(drawn.ui.offerSeen)
        assertEquals(0, drawn.left)
        assertFalse(linked.ui.offerSeen)
        assertTrue(linked.vm.state.value.linked)
    }

    @Test
    fun `the setup step stays on no plans while the free month can start, and leaves when it cannot`() = runTest {
        val open = watching(Setup(RecordingStore(emptyList(), sells = false).apply { held = null }, month = FakeFreeMonth(FreeMonthState.AVAILABLE)))
        val used = watching(Setup(RecordingStore(emptyList(), sells = false).apply { held = null }, facts = FakeFacts().apply { trial = true }, month = FakeFreeMonth(FreeMonthState.NONE)))

        assertEquals(0, open.left)
        assertTrue(open.vm.state.value.canStartTrial)
        assertTrue(open.ui.offerSeen)
        assertEquals(1, used.left)
    }

    @Test
    fun `Start free month starts it and marks the offer seen, and the screen leaves by itself`() = runTest {
        val setup = watching(Setup(RecordingStore(emptyList(), sells = false).apply { held = null }, month = FakeFreeMonth(FreeMonthState.AVAILABLE)))
        // Drawing the offer set the flag already
        setup.ui.offerSeen = false

        setup.vm.startFreeMonth()

        assertEquals(1, setup.month.started)
        assertTrue(setup.ui.offerSeen)
        assertEquals(0, setup.left)
    }

    @Test
    fun `a tap on buy waits for the keys document, and says so when it never comes`() = runTest {
        val store = RecordingStore(listOf(yearly))
        val setup = watching(Setup(store, facts = FakeFacts(keys = false)))

        setup.vm.buy(mock<Activity>())
        advanceTimeBy(PaywallViewModel.KEYS_WAIT_MS + 1)
        assertEquals(PaywallNotice.FAILED, setup.vm.state.value.answer)
        assertTrue(store.bought.isEmpty())

        setup.vm.buy(mock<Activity>())
        setup.facts.keys = true
        advanceTimeBy(PaywallViewModel.KEYS_RETRY_MS + 1)
        assertEquals(listOf(yearly), store.bought)
    }

    @Test
    fun `a purchase waiting for the store cannot be bought again`() = runTest {
        val store = RecordingStore(listOf(yearly)).apply { held = listOf(held(PlayProducts.SOLO, state = HeldState.PENDING)) }
        val setup = watching(Setup(store))

        setup.vm.buy(mock<Activity>())

        assertTrue(setup.vm.state.value.pending)
        assertTrue(store.bought.isEmpty())
    }

    private fun changing(store: RecordingStore, ui: FakeUiState = FakeUiState(enforcedNow = true, hadSubscription = true)) = Setup(store.apply { held = listOf(held(PlayProducts.SOLO)) }, ui, FakeFacts(batch = true), PaywallReason.CHANGE)

    @Test
    fun `a plan change stays open while the plan is active, leaves the held base plan out, and closes when the new purchase arrives`() = runTest {
        val store = RecordingStore(listOf(yearly, monthly))
        val setup = watching(changing(store, FakeUiState(enforcedNow = true, hadSubscription = true).apply { lastBasePlan = basePlanOf("nyx", "yearly", "token-nyx") }))
        assertEquals(listOf(monthly), setup.vm.state.value.choices)
        assertEquals(0, setup.left)

        setup.vm.buy(mock<Activity>())
        assertEquals(listOf(true), store.replaced)
        assertEquals(0, setup.left)

        (store.changes as kotlinx.coroutines.flow.MutableSharedFlow).emit(Unit)
        assertEquals("the purchase held before is not the new one", 0, setup.left)

        store.held = listOf(held(PlayProducts.SOLO, token = "new"))
        (store.changes as kotlinx.coroutines.flow.MutableSharedFlow).emit(Unit)
        assertEquals(1, setup.left)
    }

    @Test
    fun `choosing the plan already held says so and stays`() = runTest {
        val store = RecordingStore(listOf(yearly, monthly)).apply { outcome = PurchaseOutcome.ALREADY_OWNED }
        val setup = watching(changing(store))

        setup.vm.buy(mock<Activity>())

        assertEquals(PaywallNotice.ALREADY_THIS_PLAN, setup.vm.state.value.answer)
        assertEquals(0, setup.left)
    }

    @Test
    fun `nothing leaves after the person pressed Continue free`() = runTest {
        val setup = watching(Setup(RecordingStore(listOf(yearly))))

        setup.vm.continueFree()
        assertTrue(setup.ui.offerSeen)
        setup.ui.setEnforced(false)
        setup.store.held = listOf(held(PlayProducts.SOLO))
        advanceTimeBy(PaywallViewModel.LOAD_MS + 1)

        assertEquals(0, setup.left)
    }
}
