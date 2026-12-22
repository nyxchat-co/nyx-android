package com.nyx.nyxchat.domain.pay

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayHoldingTest {
    @Test
    fun `only a completed purchase of our products is a credential`() {
        data class Case(val name: String, val holding: PlayHolding, val credentials: Int)
        listOf(
            Case("solo purchased", held("nyx"), 1),
            Case("family purchased", held("nyx_family"), 1),
            Case("pending", held("nyx", state = HeldState.PENDING), 0),
            Case("unspecified state", held("nyx", state = HeldState.OTHER), 0),
            Case("foreign product", held("other"), 0),
        ).forEach { case ->
            val credentials = credentialsOf(listOf(case.holding))
            assertEquals(case.name, case.credentials, credentials.size)
            credentials.forEach { assertEquals("play", it.kind) }
        }
    }

    @Test
    fun `a purchase Play has not seen acknowledged comes first and says so`() {
        val credentials = credentialsOf(listOf(held("nyx"), held("nyx_family", acknowledged = false)))

        assertEquals(listOf(true, false), credentials.map { it.unacknowledged })
    }

    @Test
    fun `the trial offer is chosen only when the store lists it`() {
        val price = OfferPhase("EUR 24.99", "P1Y", 24_990_000)
        val free = OfferPhase("Free", "P1M", 0)
        val base = StoreOffer("nyx", "yearly", null, "base-token", listOf(price))
        val trial = StoreOffer("nyx", "yearly", "trial-1m", "trial-token", listOf(free, price))

        val withTrial = planChoices(listOf(base, trial)).single()
        val without = planChoices(listOf(base)).single()

        assertEquals("trial-token", withTrial.offerToken)
        assertEquals(true, withTrial.freeTrial)
        assertEquals("EUR 24.99", withTrial.formattedPrice)
        assertEquals("base-token", without.offerToken)
        assertEquals(false, without.freeTrial)
    }

    @Test
    fun `a foreign product is left out and the family plan comes last`() {
        val phase = OfferPhase("EUR 1", "P1Y", 1_000_000)
        val offers = listOf(
            StoreOffer("nyx_family", "yearly", null, "f", listOf(phase)),
            StoreOffer("other", "yearly", null, "x", listOf(phase)),
            StoreOffer("nyx", "yearly", null, "s", listOf(phase)),
        )

        assertEquals(listOf("nyx", "nyx_family"), planChoices(offers).map { it.productId })
    }

    @Test
    fun `a holding and a credential keep the token out of their text`() {
        assertEquals(false, "token" in held("nyx").toString())
        assertEquals(false, "token" in credentialsOf(listOf(held("nyx"))).single().toString())
    }
}
