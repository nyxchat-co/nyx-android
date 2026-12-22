package com.nyx.nyxchat.domain.pay

/** Google Play as the app sees it: what the account holds, what it may buy, and the buying. Nothing here is stored. */
interface PlayStore {
    /** False in a build that has no store at all: nothing can be bought or restored, only a code redeemed. */
    val sells: Boolean get() = true

    /** What the account holds now, read from Play each time; null when Play cannot be reached. */
    suspend fun holdings(): List<PlayHolding>?

    /** The plans the store sells to this account, with its own formatted prices; empty when Play cannot be reached. */
    suspend fun choices(): List<PlanChoice>

    /** With [replace], the purchase the account holds now becomes [choice] instead of a second one beside it. */
    suspend fun purchase(activity: PurchaseHost, choice: PlanChoice, replace: Boolean = false): PurchaseOutcome

    /** Emits when a purchase update or a restore changed what the account holds. */
    val changes: kotlinx.coroutines.flow.Flow<Unit>

    /** Reads Play again and lets the engine issue: the Restore row. */
    suspend fun restore(): RestoreResult
}

enum class RestoreResult { RESTORED, NOTHING, UNREACHABLE }
