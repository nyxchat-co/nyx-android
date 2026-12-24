package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.auth.ChatsDamagedException
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionGateTest {
    private val ui = FakeUiState(enforcedNow = true)
    private val facts = FakeFacts()
    private val store = object : FakePlayStore() {
        var plans = listOf(PlanChoice(PlayProducts.SOLO, "yearly", "token", "24.99", "P1Y", freeTrial = true))
        override suspend fun choices() = plans
    }
    private val requests = PaywallRequests()
    private val gate = SubscriptionGate(subscriptionUseCase(ui, facts, store), ui, requests, store, FreeMonth.None)

    @Test
    fun `a person who met the store without plans gets the banner once it has them, not the arrival paywall, until it is closed`() = runTest {
        val plansBack = PlansBack(ui)
        val missed = SubscriptionGate(subscriptionUseCase(ui, facts, store), ui, requests, store, FreeMonth.None, plansBack)
        ui.storeMissed = true

        assertFalse(missed.offerOnArrival())
        assertTrue(plansBack.shown.value)
        assertNull(requests.pending.value)

        plansBack.close()
        assertFalse(ui.storeMissed)
        assertFalse(plansBack.shown.value)
    }

    @Test
    fun `the plans banner never shows on a linked device`() = runTest {
        val plansBack = PlansBack(ui)
        val linked = SubscriptionGate(subscriptionUseCase(ui, FakeFacts(linked = true), store), ui, requests, store, FreeMonth.None, plansBack)
        ui.storeMissed = true

        linked.offerOnArrival()

        assertFalse(plansBack.shown.value)
        assertFalse(ui.storeMissed)
    }

    @Test
    fun `a free account is sent to the paywall and an active one goes on`() = runTest {
        assertTrue(gate.blocks(PaywallReason.GROUP))
        assertEquals(PaywallReason.GROUP, requests.pending.value)

        requests.taken(PaywallReason.GROUP)
        store.held = listOf(held("nyx"))

        assertFalse(gate.blocks(PaywallReason.CALL))
        assertNull(requests.pending.value)
    }

    @Test
    fun `a status the lock or a damaged database refuses lets nothing go on and opens no paywall`() = runTest {
        val refusing = object : SubscriptionFacts by facts {
            override suspend fun isLinked(): Boolean = throw ChatsDamagedException(IllegalStateException())
        }

        assertTrue(SubscriptionGate(subscriptionUseCase(ui, refusing, store), ui, requests, store, FreeMonth.None).blocks(PaywallReason.GROUP))

        assertNull(requests.pending.value)
    }

    @Test
    fun `nothing gates while the mediator does not enforce`() = runTest {
        ui.enforcedNow = false

        assertFalse(gate.blocks(PaywallReason.GROUP))
        assertNull(requests.pending.value)
    }

    @Test
    fun `the paywall opens on arrival while its plans were never drawn, and never sets the flag itself`() = runTest {
        assertTrue(gate.offerOnArrival())
        assertEquals(PaywallReason.ARRIVAL, requests.pending.value)
        assertFalse(ui.offerSeen)
        requests.taken(PaywallReason.ARRIVAL)

        ui.offerSeen = true
        assertFalse(gate.offerOnArrival())

        assertNull(requests.pending.value)
    }

    @Test
    fun `the arrival offer waits for an account that wants one and a store with plans`() = runTest {
        listOf(
            "no plans to draw" to { store.plans = emptyList() },
            "a linked device" to { facts.linked = true },
            "tokens held already" to { facts.tokens = 5 },
            "a kept code" to { facts.code = true },
        ).forEach { (name, arrange) ->
            arrange()

            gate.offerOnArrival()

            assertNull(name, requests.pending.value)
            store.plans = listOf(PlanChoice(PlayProducts.SOLO, "yearly", "token", "24.99", "P1Y", freeTrial = true))
            facts.linked = false
            facts.tokens = 0
            facts.code = false
        }
    }

    @Test
    fun `setup ends on the step unless the account wants no offer or the status cannot be read`() = runTest {
        assertTrue(gate.offersAtSetupEnd())

        facts.tokens = 5
        assertFalse(gate.offersAtSetupEnd())

        val slow = object : SubscriptionFacts by facts {
            override suspend fun lapsed(): Boolean {
                kotlinx.coroutines.delay(Long.MAX_VALUE)
                return false
            }
        }
        val late = SubscriptionGate(subscriptionUseCase(ui, slow, store), ui, requests, store, FreeMonth.None)
        assertTrue(late.offersAtSetupEnd())

        val closed = object : SubscriptionFacts by facts {
            override suspend fun lapsed(): Boolean = throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
        }
        assertFalse(SubscriptionGate(subscriptionUseCase(ui, closed, store), ui, requests, store, FreeMonth.None).offersAtSetupEnd())
    }

    @Test
    fun `setup never ends on the subscription step where the store sells nothing and there is no free month`() = runTest {
        val noStore = FakePlayStore(held = null, sells = false)

        assertFalse(SubscriptionGate(subscriptionUseCase(ui, facts, noStore), ui, requests, noStore, FreeMonth.None).offersAtSetupEnd())
    }

    @Test
    fun `with no store the step and the arrival offer are there while the free month can start, plans or not`() = runTest {
        val noStore = FakePlayStore(held = null, sells = false)
        val month = FakeFreeMonth(FreeMonthState.AVAILABLE)
        val free = SubscriptionGate(subscriptionUseCase(ui, facts, noStore, month), ui, requests, noStore, month)
        assertTrue(free.offersAtSetupEnd())
        assertTrue(free.offerOnArrival())
        assertEquals(PaywallReason.ARRIVAL, requests.pending.value)
        requests.taken(PaywallReason.ARRIVAL)

        listOf(
            "started before" to { facts.trial = true },
            "asked for" to { month.current = FreeMonthState.STARTING },
            "not offered" to { month.current = FreeMonthState.NONE },
            "a linked device" to { facts.linked = true },
            "not enforced" to { ui.enforcedNow = false },
        ).forEach { (name, arrange) ->
            arrange()

            assertFalse(name, free.offersAtSetupEnd())
            assertFalse(name, free.offerOnArrival())

            month.current = FreeMonthState.AVAILABLE
            facts.trial = false
            facts.linked = false
            ui.enforcedNow = true
        }
    }

    @Test
    fun `a person whose subscription ended is sent to the paywall by a gate`() = runTest {
        facts.lapsedNow = true

        assertTrue(gate.blocks(PaywallReason.CALL))
        assertEquals(PaywallReason.CALL, requests.pending.value)
    }

    @Test
    fun `an ended account is not greeted with the paywall on arrival`() = runTest {
        facts.lapsedNow = true

        gate.offerOnArrival()

        assertNull(requests.pending.value)
    }
}
