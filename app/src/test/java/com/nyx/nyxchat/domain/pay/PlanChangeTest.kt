package com.nyx.nyxchat.domain.pay

import org.junit.Assert.assertEquals
import org.junit.Test

class PlanChangeTest {
    @Test
    fun `the money of a change follows whether the product changes`() {
        listOf(
            Triple(PlayProducts.SOLO, PlayProducts.SOLO, Replacement.WITHOUT_PRORATION),
            Triple(PlayProducts.FAMILY, PlayProducts.FAMILY, Replacement.WITHOUT_PRORATION),
            Triple(PlayProducts.SOLO, PlayProducts.FAMILY, Replacement.WITH_TIME_PRORATION),
            Triple(PlayProducts.FAMILY, PlayProducts.SOLO, Replacement.WITH_TIME_PRORATION),
        ).forEach { (held, wanted, mode) -> assertEquals("$held to $wanted", mode, replacementFor(held, wanted)) }
    }

    @Test
    fun `the plan held now is left out only as far as Play and this install can tell`() {
        val yearly = PlanChoice(PlayProducts.SOLO, "yearly", "ty", "24.99", "P1Y", freeTrial = false)
        val monthly = PlanChoice(PlayProducts.SOLO, "monthly", "tm", "2.99", "P1M", freeTrial = false)
        val family = PlanChoice(PlayProducts.FAMILY, "monthly", "tf", "7.99", "P1M", freeTrial = false)
        val all = listOf(yearly, monthly, family)

        listOf(
            Triple("a family holding drops the family plan", held(PlayProducts.FAMILY) to null, listOf(yearly, monthly)),
            Triple("a solo holding drops the base plan bought last", held(PlayProducts.SOLO) to basePlanOf("nyx", "yearly", "token-nyx"), listOf(monthly, family)),
            Triple("a base plan remembered of another purchase says nothing", held(PlayProducts.SOLO) to basePlanOf("nyx", "yearly", "older"), all),
            Triple("a solo holding with no base plan remembered shows both", held(PlayProducts.SOLO) to null, all),
            Triple("a base plan of another product says nothing of a solo holding", held(PlayProducts.SOLO) to basePlanOf("nyx_family", "monthly", "token-nyx"), all),
        ).forEach { (name, held, expected) ->
            assertEquals(name, expected, choicesToChange(all, held.first, held.second))
        }
    }
}
