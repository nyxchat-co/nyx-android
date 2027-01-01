package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SubscriptionStatusTest {
    private data class UsedUp(
        val name: String,
        val holdings: List<PlayHolding>? = emptyList(),
        val code: Boolean = false,
        val familyCode: Boolean = false,
        val lifetime: Boolean = false,
        val storeThrough: LocalDate? = null,
        val codeThrough: LocalDate? = null,
        val lapsed: Boolean = false,
        val linked: Boolean = false,
        val batch: Boolean = false,
        val month: FreeMonthState = FreeMonthState.NONE,
        val tier: Tier,
        val until: Boolean,
    )

    @Test
    fun `a used up month is said only while something held pays on the first of the next, and ends nothing`() {
        val solo = listOf(held("nyx"))
        val canceled = listOf(held("nyx", renewing = false))
        fun day(month: Int, day: Int, year: Int = 2026) = LocalDate.of(year, month, day)
        listOf(
            UsedUp("nothing held reads as before", tier = Tier.ENDED, until = false),
            UsedUp("a renewing store plan", holdings = solo, tier = Tier.ACTIVE, until = true),
            UsedUp("a canceled one paid past the first", holdings = canceled, storeThrough = day(1, 3, 2027), tier = Tier.ACTIVE, until = true),
            UsedUp("a canceled one that ends on the first", holdings = canceled, storeThrough = day(1, 2, 2027), tier = Tier.ACTIVE, until = false),
            UsedUp("a canceled one with no known end has nothing to say it is paid then", holdings = canceled, tier = Tier.ACTIVE, until = false),
            UsedUp("a canceled one whose date is from before a renewal", holdings = canceled, storeThrough = day(12, 1), tier = Tier.ACTIVE, until = false),
            UsedUp("a store plan that cannot be asked about", holdings = null, tier = Tier.FREE, until = false),
            UsedUp("a code with no known end", code = true, tier = Tier.FREE, until = true),
            UsedUp("a code paid past the first", code = true, codeThrough = day(1, 2, 2027), tier = Tier.FREE, until = true),
            UsedUp("a code paid through the first", code = true, codeThrough = day(1, 1, 2027), tier = Tier.FREE, until = false),
            UsedUp("a day already past belongs to an earlier code", code = true, codeThrough = day(12, 1), tier = Tier.FREE, until = true),
            UsedUp("a lifetime code", code = true, lifetime = true, codeThrough = day(12, 20), tier = Tier.FREE, until = true),
            UsedUp("a family member code", familyCode = true, codeThrough = day(12, 20), tier = Tier.FREE, until = true),
            UsedUp("a free month that ends this month", month = FreeMonthState.USED, codeThrough = day(12, 20), tier = Tier.FREE, until = false),
            UsedUp("a lapse", code = true, lapsed = true, tier = Tier.ENDED, until = false),
            UsedUp("a linked device", code = true, linked = true, tier = Tier.FREE, until = false),
            UsedUp("a batch that is in", code = true, batch = true, tier = Tier.ACTIVE, until = false),
        ).forEach { case ->
            val status = subscriptionStatus(
                enforced = true, lapsed = case.lapsed, hasBatch = case.batch, tokensLeft = 0, holdings = case.holdings, hasCode = case.code,
                hasFamilyCode = case.familyCode, hasLifetime = case.lifetime, lastBought = Plan.SOLO, hadSubscription = true, isLinked = case.linked,
                freeMonth = case.month, storePaidThrough = case.storeThrough, codePaidThrough = case.codeThrough, monthUsedUp = true,
                today = day(12, 10),
            )

            assertEquals(case.name, case.tier, status.tier)
            assertEquals(case.name, if (case.until) day(1, 1, 2027) else null, status.monthUsedUpUntil)
            assertFalse(case.name, status.trialStarting)
        }
    }

    private data class Case(
        val name: String,
        val lapsed: Boolean = false,
        val tokens: Int = 0,
        val batch: Boolean = tokens > 0,
        val linked: Boolean = false,
        val holdings: List<PlayHolding>? = emptyList(),
        val code: Boolean = false,
        val familyCode: Boolean = false,
        val lifetime: Boolean = false,
        val last: Plan? = null,
        val tier: Tier,
        val plan: Plan?,
        val renews: Boolean? = null,
        val had: Boolean = false,
        val endedWithinMonth: Boolean = false,
        val wantsOffer: Boolean = false,
        val isLifetime: Boolean = false,
        val month: FreeMonthState = FreeMonthState.NONE,
        val startsTrial: Boolean = false,
        val trialStarting: Boolean = month == FreeMonthState.STARTING,
    )

    @Test
    fun `the tier and the plan follow the lapse, the tokens and the purchase`() {
        listOf(
            Case("nothing", tier = Tier.FREE, plan = null, wantsOffer = true),
            Case("a solo purchase", holdings = listOf(held("nyx")), tier = Tier.ACTIVE, plan = Plan.SOLO, renews = true),
            Case("a family purchase that stopped renewing", holdings = listOf(held("nyx_family", renewing = false)), tier = Tier.ACTIVE, plan = Plan.FAMILY, renews = false),
            Case("tokens from a family member code", familyCode = true, code = true, tokens = 20, tier = Tier.ACTIVE, plan = Plan.FAMILY_MEMBER),
            Case("tokens from a code", code = true, tokens = 20, tier = Tier.ACTIVE, plan = Plan.CODE),
            Case("tokens from a lifetime code", code = true, lifetime = true, tokens = 20, tier = Tier.ACTIVE, plan = Plan.LIFETIME, isLifetime = true),
            Case("a lifetime code the issuer then refused is Free", code = true, lifetime = true, lapsed = true, tokens = 5, tier = Tier.ENDED, plan = Plan.LIFETIME),
            Case("a Play holding is shown over a lifetime code", code = true, lifetime = true, tokens = 20, holdings = listOf(held("nyx")), tier = Tier.ACTIVE, plan = Plan.SOLO, renews = true),
            Case("a pending purchase is no subscription", holdings = listOf(held("nyx", state = HeldState.PENDING)), tier = Tier.FREE, plan = null, wantsOffer = true),
            Case("a kept code with no tokens yet is no offer", code = true, tier = Tier.FREE, plan = Plan.CODE),
            Case("every token of the month spent is still active", batch = true, tokens = 0, last = Plan.SOLO, holdings = null, tier = Tier.ACTIVE, plan = Plan.SOLO),
            Case("a purchase that ended while Play cannot be reached is not ended, nor offered another", had = true, holdings = null, tier = Tier.FREE, plan = null),
            Case("a subscriber with no tokens yet while Play does not answer keeps the plan last held, never Free", had = true, last = Plan.FAMILY, holdings = null, tier = Tier.FREE, plan = Plan.FAMILY),
            Case("of two purchases the one that renews counts", holdings = listOf(held("nyx_family", renewing = false), held("nyx")), tier = Tier.ACTIVE, plan = Plan.SOLO, renews = true),
            Case("a linked device before its tokens is free and offered nothing", linked = true, had = true, holdings = listOf(held("nyx")), tier = Tier.FREE, plan = null),
            Case("the issuer found nobody entitled", lapsed = true, tier = Tier.ENDED, plan = null),
            Case("Play ended or refunded what the person had", had = true, tier = Tier.ENDED, plan = null),
            Case("a purchase held again after one that ended", had = true, holdings = listOf(held("nyx")), tier = Tier.ACTIVE, plan = Plan.SOLO, renews = true),
            Case("lapsed with tokens left for the month", code = true, lapsed = true, tokens = 5, tier = Tier.ENDED, plan = Plan.CODE),
            Case("tokens left after the purchase ended", had = true, last = Plan.FAMILY, tokens = 5, tier = Tier.ACTIVE, plan = Plan.FAMILY, endedWithinMonth = true),
            Case("tokens left and Play out of reach", had = true, last = Plan.SOLO, holdings = null, tokens = 5, tier = Tier.ACTIVE, plan = Plan.SOLO),
            Case("a free month that can start, with no store", holdings = null, month = FreeMonthState.AVAILABLE, tier = Tier.FREE, plan = null, wantsOffer = true, startsTrial = true),
            Case("a free month that was asked for", holdings = null, month = FreeMonthState.STARTING, tier = Tier.FREE, plan = null),
            Case("a free month started, its tokens not in yet, is starting and never free", holdings = null, month = FreeMonthState.USED, tier = Tier.FREE, plan = Plan.TRIAL, trialStarting = true),
            Case("a free month running", holdings = null, month = FreeMonthState.USED, tokens = 20, tier = Tier.ACTIVE, plan = Plan.TRIAL),
            Case("a free month the issuer ended", holdings = null, month = FreeMonthState.USED, batch = true, lapsed = true, tier = Tier.ENDED, plan = Plan.TRIAL),
            Case("a real code replaces the free month", holdings = null, month = FreeMonthState.USED, code = true, tokens = 20, tier = Tier.ACTIVE, plan = Plan.CODE),
            Case("a backup of a started free month restored where a store sells", month = FreeMonthState.USED, tokens = 20, tier = Tier.ACTIVE, plan = Plan.TRIAL),
            Case("a linked device is never offered the free month", holdings = null, linked = true, month = FreeMonthState.AVAILABLE, tier = Tier.FREE, plan = null),
        ).forEach { case ->
            val status = subscriptionStatus(enforced = true, lapsed = case.lapsed, hasBatch = case.batch, tokensLeft = case.tokens, holdings = case.holdings, hasCode = case.code, hasFamilyCode = case.familyCode, hasLifetime = case.lifetime, lastBought = case.last, hadSubscription = case.had, isLinked = case.linked, freeMonth = case.month)
            assertEquals(case.name, case.tier, status.tier)
            assertEquals(case.name, case.plan, status.plan)
            assertEquals(case.name, case.renews, status.autoRenews)
            assertEquals(case.name, case.endedWithinMonth, status.endedWithinMonth)
            assertEquals(case.name, case.wantsOffer, status.wantsOffer)
            assertEquals(case.name, case.isLifetime, status.isLifetime)
            assertEquals(case.name, case.startsTrial, status.canStartTrial)
            assertEquals(case.name, case.trialStarting, status.trialStarting)
        }
    }

    private data class DateCase(
        val name: String,
        val holdings: List<PlayHolding>? = emptyList(),
        val tokens: Int = 5,
        val code: Boolean = false,
        val familyCode: Boolean = false,
        val lifetime: Boolean = false,
        val linked: Boolean = false,
        val lapsed: Boolean = false,
        val month: FreeMonthState = FreeMonthState.NONE,
        val store: LocalDate? = null,
        val told: LocalDate? = null,
        val choices: List<PlanChoice> = emptyList(),
        val base: String? = null,
        val label: DateLabel?,
        val date: LocalDate? = null,
        val days: Int? = null,
        val billing: BillingPeriod? = null,
    )

    @Test
    fun `the date row says what is paid for, until when, and how it bills`() {
        val today = LocalDate.of(2026, 12, 10)
        fun day(month: Int, dayOfMonth: Int, year: Int = 2026) = LocalDate.of(year, month, dayOfMonth)
        val monthly = PlanChoice("nyx", "monthly", "offer", "2.99", "P1M", freeTrial = false)
        val yearly = PlanChoice("nyx", "yearly", "offer", "24.99", "P1Y", freeTrial = false)
        val boughtMonthly = basePlanOf("nyx", "monthly", "token-nyx")
        val boughtYearly = basePlanOf("nyx", "yearly", "token-nyx")
        listOf(
            DateCase("renewing monthly, a month away", holdings = listOf(held("nyx")), store = day(1, 11, 2027), choices = listOf(monthly, yearly), base = boughtMonthly, label = DateLabel.RENEWS_ON, date = day(1, 10, 2027), billing = BillingPeriod.MONTHLY),
            DateCase("renewing, thirty days left are said", holdings = listOf(held("nyx")), store = day(1, 10, 2027), choices = listOf(monthly), base = boughtMonthly, label = DateLabel.RENEWS_ON, date = day(1, 9, 2027), days = 30, billing = BillingPeriod.MONTHLY),
            DateCase("renewing yearly", holdings = listOf(held("nyx")), store = day(12, 11, 2027), choices = listOf(monthly, yearly), base = boughtYearly, label = DateLabel.RENEWS_ON, date = day(12, 10, 2027), billing = BillingPeriod.YEARLY),
            DateCase("a yearly plan is told by a date past a month when the base plan is not remembered", holdings = listOf(held("nyx")), store = day(6, 1, 2027), label = DateLabel.RENEWS_ON, date = day(5, 31, 2027), billing = BillingPeriod.YEARLY),
            DateCase("a monthly renewal since passed rolls on a month", holdings = listOf(held("nyx")), store = day(11, 20), choices = listOf(monthly), base = boughtMonthly, label = DateLabel.RENEWS_ON, date = day(12, 19), days = 9, billing = BillingPeriod.MONTHLY),
            DateCase("a roll forward keeps the end of a short month", holdings = listOf(held("nyx")), store = day(10, 1), choices = listOf(monthly), base = boughtMonthly, label = DateLabel.RENEWS_ON, date = day(12, 30), days = 20, billing = BillingPeriod.MONTHLY),
            DateCase("a renewal since passed with no known period names no date", holdings = listOf(held("nyx")), store = day(11, 20), label = DateLabel.RENEWS_ON),
            DateCase("a renewal the issuer never dated names no date", holdings = listOf(held("nyx")), label = DateLabel.RENEWS_ON),
            DateCase("renewal off ends on the last paid day", holdings = listOf(held("nyx", renewing = false)), store = day(1, 11, 2027), label = DateLabel.ENDS_ON, date = day(1, 10, 2027), billing = null),
            DateCase("renewal off, the month's tokens outlive an earlier day", holdings = listOf(held("nyx", renewing = false)), store = day(12, 20), label = DateLabel.ENDS_ON, date = day(12, 31), days = 21),
            DateCase("a purchase that ended works to the end of the month", holdings = emptyList(), label = DateLabel.ENDS_ON, date = day(12, 31), days = 21),
            DateCase("a refunded purchase ignores its stored date", holdings = emptyList(), store = day(1, 11, 2027), label = DateLabel.ENDS_ON, date = day(12, 31), days = 21),
            DateCase("Play out of reach says nothing of the end", holdings = null, label = null),
            DateCase("a code is valid until its last paid day", code = true, told = day(3, 1, 2027), label = DateLabel.VALID_UNTIL, date = day(2, 28, 2027)),
            DateCase("a code with no date is valid to the end of the month", code = true, label = DateLabel.VALID_UNTIL, date = day(12, 31), days = 21),
            DateCase("a free month always says its days left, its last day counted", holdings = null, month = FreeMonthState.USED, told = day(3, 1, 2027), label = DateLabel.ENDS_ON, date = day(2, 28, 2027), days = 81),
            DateCase("a free month of thirty days says thirty on its first day", holdings = null, month = FreeMonthState.USED, told = day(1, 9, 2027), label = DateLabel.ENDS_ON, date = day(1, 8, 2027), days = 30),
            DateCase("a free month ends on its own last day, not at the month's end", holdings = null, month = FreeMonthState.USED, told = day(12, 20), label = DateLabel.ENDS_ON, date = day(12, 19), days = 10),
            DateCase("a free month past its last day has ended, tokens left or not", holdings = null, month = FreeMonthState.USED, told = day(12, 5), label = DateLabel.ENDED_ON, date = day(12, 4)),
            DateCase("a lifetime code is told no date", code = true, lifetime = true, told = day(1, 1, 2027), label = null),
            DateCase("a family member is told no date", familyCode = true, code = true, told = day(3, 1, 2027), label = null),
            DateCase("a linked device is told no date", linked = true, store = day(3, 1, 2027), label = null),
            DateCase("an ended plan says the day it ended", lapsed = true, tokens = 0, store = day(11, 20), label = DateLabel.ENDED_ON, date = day(11, 19)),
            DateCase("an ended plan with a day to come says none", lapsed = true, tokens = 0, store = day(2, 1, 2027), label = DateLabel.ENDED_ON),
            DateCase("nothing held says nothing", tokens = 0, label = null),
        ).forEach { case ->
            val status = subscriptionStatus(
                enforced = true, lapsed = case.lapsed, hasBatch = case.tokens > 0, tokensLeft = case.tokens, holdings = case.holdings,
                hasCode = case.code, hasFamilyCode = case.familyCode, hasLifetime = case.lifetime, lastBought = Plan.SOLO.takeIf { case.tokens > 0 && case.holdings?.isEmpty() == true && !case.code },
                hadSubscription = case.tokens > 0 && case.holdings?.isEmpty() == true && !case.code,
                isLinked = case.linked, freeMonth = case.month, storePaidThrough = case.store, codePaidThrough = case.told,
                choices = case.choices, lastBasePlan = case.base, today = today,
            )
            assertEquals(case.name, case.label, status.dateLabel)
            assertEquals(case.name, case.date, status.date)
            assertEquals(case.name, case.days, status.daysLeft)
            assertEquals(case.name, case.billing, status.billing)
        }
    }

    @Test
    fun `a linked device with the tokens it was given has nothing that ended and nothing to buy or manage`() {
        val status = subscriptionStatus(enforced = true, lapsed = false, hasBatch = true, tokensLeft = 5, holdings = emptyList(), hasCode = false, lastBought = null, hadSubscription = true, isLinked = true)

        assertEquals(Tier.ACTIVE, status.tier)
        assertFalse(status.endedWithinMonth)
        assertFalse(status.canSubscribe)
        assertFalse(status.managedInPlay)
    }

    @Test
    fun `a plan can be changed only while a renewing purchase of ours is held, with nothing pending, on the main device`() {
        listOf(
            "renewing" to (listOf(held("nyx")) to true),
            "cancelled but not ended" to (listOf(held("nyx", renewing = false)) to false),
            "another purchase pending" to (listOf(held("nyx"), held("nyx_family", state = HeldState.PENDING)) to false),
            "nothing held" to (emptyList<PlayHolding>() to false),
        ).forEach { (name, case) ->
            val status = subscriptionStatus(enforced = true, lapsed = false, hasBatch = true, tokensLeft = 5, holdings = case.first, hasCode = false, lastBought = null, hadSubscription = true)
            assertEquals(name, case.second, status.canChangePlan)
        }
    }

    @Test
    fun `a lifetime code beside a Play subscription is told of only while that one renews`() {
        val renewing = listOf(held("nyx"))
        fun told(holdings: List<PlayHolding>, lifetime: Boolean = true, lapsed: Boolean = false, linked: Boolean = false) = subscriptionStatus(enforced = true, lapsed = lapsed, hasBatch = true, tokensLeft = 5, holdings = holdings, hasCode = true, hasLifetime = lifetime, lastBought = Plan.SOLO, hadSubscription = true, isLinked = linked).lifetimeBeside

        assertTrue("renewing", told(renewing))
        assertFalse("cancelled", told(listOf(held("nyx", renewing = false))))
        assertFalse("nothing bought in Play", told(emptyList()))
        assertFalse("a code that ends", told(renewing, lifetime = false))
        assertFalse("the issuer found nobody entitled", told(renewing, lapsed = true))
        assertFalse("a linked device", told(renewing, linked = true))
    }

    @Test
    fun `the free note of the code screen shows only for an account known to be free`() {
        fun status(
            tier: Tier = Tier.FREE,
            plan: Plan? = null,
            enforced: Boolean = true,
            linked: Boolean = false,
            canSubscribe: Boolean = true,
            month: FreeMonthState = FreeMonthState.NONE,
        ) = SubscriptionStatus(enforced = enforced, tier = tier, plan = plan, autoRenews = null, tokensLeft = 0, canSubscribe = canSubscribe, isLinked = linked, freeMonth = month)

        listOf(
            Triple("free, Play answered", status(), true),
            Triple("free, free month on offer", status(month = FreeMonthState.AVAILABLE), true),
            Triple("ended", status(tier = Tier.ENDED, plan = Plan.SOLO), true),
            Triple("a subscription", status(tier = Tier.ACTIVE, plan = Plan.SOLO, canSubscribe = false), false),
            Triple("an activation code", status(tier = Tier.ACTIVE, plan = Plan.CODE), false),
            Triple("a running free month", status(tier = Tier.ACTIVE, plan = Plan.TRIAL), false),
            Triple("a free month starting", status(month = FreeMonthState.STARTING), false),
            Triple("payment not enforced", status(enforced = false), false),
            Triple("a linked device", status(linked = true, canSubscribe = false), false),
            Triple("Play not answered", status(canSubscribe = false), false),
        ).forEach { (name, status, shown) -> assertEquals(name, shown, status.isKnownFree(sells = true)) }
        assertTrue("a build that sells nothing has no Play to wait for", status(canSubscribe = false).isKnownFree(sells = false))
    }

    @Test
    fun `the chat starts left show only when they run low`() {
        fun status(tier: Tier, left: Int, issued: Boolean = true) = SubscriptionStatus(hasBatch = issued, enforced = true, tier = tier, plan = null, autoRenews = null, tokensLeft = left)

        assertFalse(status(Tier.ACTIVE, 100).showsTokensLeft)
        assertTrue(status(Tier.ACTIVE, 99).showsTokensLeft)
        assertFalse(status(Tier.FREE, 0).showsTokensLeft)
        assertFalse("bought, tokens on their way", status(Tier.ACTIVE, 0, issued = false).showsTokensLeft)
    }

    @Test
    fun `nothing shows and nothing gates while the mediator does not enforce`() = runTest {
        val facts = FakeFacts(lapsedNow = true)
        val useCase = subscriptionUseCase(FakeUiState(enforcedNow = false), facts, FakePlayStore())

        val status = useCase.current()

        assertFalse(status.gated)
        assertFalse(status.showsBanner)
        assertFalse(status.showsSettings)
    }

    @Test
    fun `the status ends quietly at the lock and is read again after the PIN`() = runTest {
        var locked = true
        val facts = object : SubscriptionFacts by FakeFacts(tokens = 5) {
            override suspend fun tokensLeft() = if (locked) throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) else 5
        }
        val useCase = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, FakePlayStore())

        assertNull(useCase().firstOrNull())

        locked = false
        assertEquals(Tier.ACTIVE, useCase().first().tier)
    }

    @Test
    fun `an enforced mediator gates the free and the ended, and lets the active through`() {
        fun status(tier: Tier) = SubscriptionStatus(enforced = true, tier = tier, plan = null, autoRenews = null, tokensLeft = 0)

        assertTrue(status(Tier.FREE).gated)
        assertTrue(status(Tier.ENDED).gated)
        assertFalse(status(Tier.ACTIVE).gated)
        assertTrue(status(Tier.ENDED).showsBanner)
        assertFalse(status(Tier.FREE).showsBanner)
    }

    @Test
    fun `the first status is the cached flag and a session changes it`() = runTest {
        val ui = FakeUiState(enforcedNow = false)
        val useCase = ObserveSubscriptionUseCase(ui, { kotlinx.coroutines.flow.flowOf(true) }, FakeFacts(), FakePlayStore(), FreeMonth.None)

        val first = useCase().first { it.enforced }

        assertTrue(first.enforced)
        assertTrue(ui.enforced())
    }

    @Test
    fun `the buy button needs a verified keys document`() = runTest {
        val useCase = subscriptionUseCase(FakeUiState(enforcedNow = true), FakeFacts(keys = false), FakePlayStore())

        assertFalse(useCase.canBuy())
        assertNull(useCase.current().plan)
    }

    @Test
    fun `the gate reads no keys document, so it never waits on the network`() = runTest {
        val facts = FakeFacts(keys = false)
        val useCase = subscriptionUseCase(FakeUiState(enforcedNow = true), facts, FakePlayStore())

        useCase.current()

        assertEquals(0, facts.keyReads)
    }

    @Test
    fun `a status that was active once is remembered, so the end of it can be told`() = runTest {
        val ui = FakeUiState(enforcedNow = true)
        val store = FakePlayStore(listOf(held("nyx")))
        val useCase = subscriptionUseCase(ui, FakeFacts(), store)

        assertEquals(Tier.ACTIVE, useCase.current().tier)
        assertTrue(ui.hadSubscription)

        store.held = emptyList()

        assertEquals(Tier.ENDED, useCase.current().tier)
    }

    @Test
    fun `a kept free month row is read in every build, and is never the plan last bought`() = runTest {
        val ui = FakeUiState(enforcedNow = true)
        val facts = FakeFacts(tokens = 5).apply { trial = true }

        val withStore = subscriptionUseCase(ui, facts, FakePlayStore(), FreeMonth.None).current()
        val linked = subscriptionUseCase(ui, FakeFacts(linked = true).apply { trial = true }, FakePlayStore(held = null), FakeFreeMonth(FreeMonthState.AVAILABLE)).current()

        assertEquals(Plan.TRIAL, withStore.plan)
        assertNull(ui.lastBought)
        assertEquals(FreeMonthState.NONE, linked.freeMonth)
    }

    @Test
    fun `a lifetime code is read from the facts and is never the plan last bought`() = runTest {
        val ui = FakeUiState(enforcedNow = true)
        val facts = FakeFacts(tokens = 5).apply {
            code = true
            lifetime = true
        }

        val status = subscriptionUseCase(ui, facts, FakePlayStore()).current()

        assertEquals(Plan.LIFETIME, status.plan)
        assertTrue(status.isLifetime)
        assertNull(ui.lastBought)
    }
}
