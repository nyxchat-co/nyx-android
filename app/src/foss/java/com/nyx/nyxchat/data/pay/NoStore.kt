package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayHolding
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.PurchaseHost
import com.nyx.nyxchat.domain.pay.PurchaseOutcome
import com.nyx.nyxchat.domain.pay.RestoreResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The store of a build that is not on Google Play. Nothing is sold: the account is free until a code is
 * redeemed or the free month ([IssuerFreeMonth]) is started. [holdings] is null, the answer of a store that cannot be reached, so the status never
 * offers a subscription and never ends one.
 */
@Singleton
class NoStore @Inject constructor() : PlayStore {
    override val sells: Boolean = false

    override suspend fun holdings(): List<PlayHolding>? = null

    override suspend fun choices(): List<PlanChoice> = emptyList()

    override suspend fun purchase(activity: PurchaseHost, choice: PlanChoice, replace: Boolean): PurchaseOutcome = PurchaseOutcome.UNAVAILABLE

    override val changes: Flow<Unit> = emptyFlow()

    override suspend fun restore(): RestoreResult = RestoreResult.UNREACHABLE
}
