package com.nyx.nyxchat.ui.settings

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.FreeMonthState
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.SubscriptionStatus
import com.nyx.nyxchat.domain.pay.Tier
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionPlanRowTest {
    private fun status(tier: Tier, plan: Plan?, canSubscribe: Boolean = false, month: FreeMonthState = FreeMonthState.NONE, hasBatch: Boolean = true, bought: Boolean = false) = SubscriptionStatus(enforced = true, tier = tier, plan = plan, autoRenews = null, tokensLeft = 0, canSubscribe = canSubscribe, hasBatch = hasBatch, freeMonth = month, boughtBefore = bought)

    @Test
    fun `the plan is named by what is paid now`() {
        listOf(
            Triple("nothing", status(Tier.FREE, null), R.string.subscription_plan_free),
            Triple("a store plan", status(Tier.ACTIVE, Plan.SOLO), R.string.subscription_plan_solo),
            Triple("an activation code", status(Tier.ACTIVE, Plan.CODE), R.string.subscription_plan_solo),
            Triple("a lifetime code reads as the plan it buys", status(Tier.ACTIVE, Plan.LIFETIME), R.string.subscription_plan_solo),
            Triple("a lifetime code the issuer refused", status(Tier.ENDED, Plan.LIFETIME), R.string.subscription_plan_free),
            Triple("a family plan", status(Tier.ACTIVE, Plan.FAMILY), R.string.subscription_plan_family),
            Triple("a family member code", status(Tier.ACTIVE, Plan.FAMILY_MEMBER), R.string.subscription_plan_family),
            Triple("a free month running", status(Tier.ACTIVE, Plan.TRIAL), R.string.subscription_plan_trial),
            Triple("a free month starting", status(Tier.FREE, Plan.TRIAL), R.string.subscription_plan_free),
            Triple("a free month starting on a build with no store", status(Tier.FREE, null, month = FreeMonthState.STARTING), R.string.subscription_plan_trial),
            Triple("a plan that ended", status(Tier.ENDED, Plan.SOLO), R.string.subscription_plan_free),
        ).forEach { (name, status, text) -> assertEquals(name, text, planName(status)) }
    }

    @Test
    fun `the offer row says what the paywall's own button says`() {
        listOf(
            Triple("a free month to start", status(Tier.FREE, null, canSubscribe = true, month = FreeMonthState.AVAILABLE), R.string.paywall_start_trial),
            Triple("nothing held", status(Tier.FREE, null, canSubscribe = true), R.string.paywall_subscribe),
            Triple("an activation code beside no purchase", status(Tier.ACTIVE, Plan.CODE, canSubscribe = true), R.string.paywall_subscribe),
            Triple("a plan that ended", status(Tier.ENDED, null, bought = true), R.string.subscription_renew),
            Triple("a code that ended, nothing bought", status(Tier.ENDED, null), R.string.paywall_subscribe),
            Triple("a purchase that ended within the month", status(Tier.ACTIVE, Plan.SOLO, canSubscribe = true, bought = true), R.string.subscription_renew),
        ).forEach { (name, status, text) -> assertEquals(name, text, offerName(status)) }
    }
}
