package com.nyx.nyxchat.domain.pay

import android.app.Activity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import java.time.LocalDate

open class FakePlayStore(var held: List<PlayHolding>? = emptyList(), override val sells: Boolean = true) : PlayStore {
    override var boughtFirstFamily = false
    override val changes: Flow<Unit> = MutableSharedFlow()
    override suspend fun holdings() = held
    open override suspend fun choices(): List<PlanChoice> = emptyList()
    open override suspend fun purchase(activity: Activity, choice: PlanChoice, replace: Boolean) = PurchaseOutcome.STARTED
    override suspend fun restore() = if (held.isNullOrEmpty()) RestoreResult.NOTHING else RestoreResult.RESTORED
}

class FakeUiState(var enforcedNow: Boolean = false, override var offerSeen: Boolean = false, override var hadSubscription: Boolean = false) : PayUiState {
    override var lastBought: Plan? = null
    override var lastBasePlan: String? = null
    override var storeMissed = false
    override fun enforced() = enforcedNow
    override fun setEnforced(value: Boolean) {
        enforcedNow = value
    }
}

class FakeFacts(var lapsedNow: Boolean = false, var tokens: Int = 0, var keys: Boolean = true, var linked: Boolean = false, var batch: Boolean = false) : SubscriptionFacts {
    override suspend fun lapsed() = lapsedNow
    override suspend fun isLinked() = linked
    override suspend fun hasBatch() = batch || tokens > 0
    override suspend fun tokensLeft() = tokens
    var code = false
    override suspend fun hasCode() = code

    var usedUp = false
    override suspend fun monthUsedUp() = usedUp

    var familyCode = false

    override suspend fun hasFamilyCode() = familyCode
    var lifetime = false
    override suspend fun hasLifetime() = lifetime
    var trial = false
    override suspend fun hasTrial() = trial
    val paidThroughs = mutableMapOf<String, LocalDate>()
    override suspend fun paidThrough(kind: String) = paidThroughs[kind]
    var keyReads = 0
    override suspend fun keysHeld(): Boolean {
        keyReads++
        return keys
    }
}

fun held(vararg products: String, state: HeldState = HeldState.PURCHASED, renewing: Boolean = true, acknowledged: Boolean = true, token: String = "token-${products.joinToString()}") = PlayHolding(products.toList(), state, renewing, token, acknowledged)

/** A free month that holds the state it is given and counts the taps. */
class FakeFreeMonth(var current: FreeMonthState) : FreeMonth {
    var started = 0
    override suspend fun state() = current
    override fun start() {
        started++
    }
    override fun resume() = Unit
}

fun subscriptionUseCase(ui: PayUiState, facts: SubscriptionFacts, store: PlayStore, freeMonth: FreeMonth = FreeMonth.None) = ObserveSubscriptionUseCase(ui, { emptyFlow() }, facts, store, freeMonth)
