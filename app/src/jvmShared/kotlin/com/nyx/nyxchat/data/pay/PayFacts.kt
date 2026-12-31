package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.database.dao.PayDao
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.domain.pay.Credential
import com.nyx.nyxchat.domain.pay.IssueCode
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.IssueResult
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.pay.PayEngine
import com.nyx.nyxchat.domain.pay.PayEpoch
import com.nyx.nyxchat.domain.pay.PayKeys
import com.nyx.nyxchat.domain.pay.PayStateStore
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.PayWallet
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.SessionEnforce
import com.nyx.nyxchat.domain.pay.SlotCodeStore
import com.nyx.nyxchat.domain.pay.SubscriptionFacts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** The last `pay.enforce` and whether the plans were drawn once, in the encrypted preferences. They are interface state, never a gate. */
@Singleton
class PayUiPrefs @Inject constructor(private val preferences: AutoDownloadPreferences) : PayUiState {
    override fun enforced(): Boolean = preferences.getString(KEY_ENFORCED) != "0"

    override fun setEnforced(value: Boolean) = preferences.putString(KEY_ENFORCED, if (value) "1" else "0")

    override var offerSeen: Boolean
        get() = preferences.getString(KEY_OFFER_SEEN) == "1"
        set(value) = preferences.putString(KEY_OFFER_SEEN, if (value) "1" else "0")

    override var hadSubscription: Boolean
        get() = preferences.getString(KEY_HAD) == "1"
        set(value) = preferences.putString(KEY_HAD, if (value) "1" else "0")

    override var lastBought: Plan?
        get() = Plan.entries.firstOrNull { it.name == preferences.getString(KEY_LAST_BOUGHT) }
        set(value) = preferences.putString(KEY_LAST_BOUGHT, value?.name.orEmpty())

    override var lastBasePlan: String?
        get() = preferences.getString(KEY_LAST_BASE)?.takeIf { it.isNotEmpty() }
        set(value) = preferences.putString(KEY_LAST_BASE, value.orEmpty())

    override var storeMissed: Boolean
        get() = preferences.getString(KEY_STORE_MISSED) == "1"
        set(value) = preferences.putString(KEY_STORE_MISSED, if (value) "1" else "0")

    private companion object {
        const val KEY_STORE_MISSED = "pay_store_missed"
        const val KEY_LAST_BASE = "pay_last_base_plan"
        const val KEY_HAD = "pay_had_subscription"
        const val KEY_LAST_BOUGHT = "pay_last_bought"
        const val KEY_ENFORCED = "pay_enforced"
        const val KEY_OFFER_SEEN = "pay_offer_seen"
    }
}

/** The enforce word of each session the mediator opens. */
@Singleton
class MediatorSessionEnforce @Inject constructor(private val control: MediatorControlClient) : SessionEnforce {
    override fun observe(): Flow<Boolean> = control.connection.map { it?.session }.filterNotNull().map { it.pay?.enforce == true }
}

/** What the engine and the wallet hold, read when the status is asked for; the wallet is behind [dagger.Lazy], so nothing here builds it before the PIN. */
@Singleton
class PayFacts @Inject constructor(
    private val state: dagger.Lazy<PayStateStore>,
    private val wallet: dagger.Lazy<PayWallet>,
    private val keys: dagger.Lazy<PayKeys>,
    private val dao: dagger.Lazy<PayDao>,
    private val devices: dagger.Lazy<PayDevices>,
) : SubscriptionFacts {
    override suspend fun lapsed(): Boolean = state.get().lapsed

    override suspend fun isLinked(): Boolean = !devices.get().isMain()

    override suspend fun hasBatch(): Boolean = wallet.get().tokenCount(PayEpoch.of(System.currentTimeMillis())) > 0

    override suspend fun tokensLeft(): Int = wallet.get().freeCount(PayEpoch.of(System.currentTimeMillis()))

    override suspend fun monthUsedUp(): Boolean = state.get().usedUp(PayEpoch.of(System.currentTimeMillis()))

    override suspend fun hasCode(): Boolean = dao.get().codes().any { it.kind != PayCodeEntity.TRIAL && it.kind != PayCodeEntity.FAMILY }

    override suspend fun hasFamilyCode(): Boolean = dao.get().codes().any { it.kind == PayCodeEntity.FAMILY }

    override suspend fun hasTrial(): Boolean = dao.get().codes().any { it.kind == PayCodeEntity.TRIAL }

    override suspend fun paidThrough(kind: String): LocalDate? = state.get().paidThrough(kind)

    override suspend fun hasLifetime(): Boolean = state.get().lifetimeOwner != null

    override suspend fun keysHeld(): Boolean = keys.get().hasFor(PayEpoch.of(System.currentTimeMillis()))
}

/** [IssueNow] over the engine, which is built on the first use. */
@Singleton
class EngineIssueNow @Inject constructor(
    private val engine: dagger.Lazy<PayEngine>,
    private val facts: PayFacts,
) : IssueNow,
    IssueCode {
    override suspend fun issue(kind: String, code: String): IssueResult = engine.get().issueWith(Credential(kind, code))

    override suspend fun now(): IssueResult {
        engine.get().resume()
        return when {
            facts.lapsed() -> IssueResult.REFUSED
            facts.hasBatch() -> IssueResult.ISSUED
            else -> IssueResult.UNKNOWN
        }
    }
}

/** The codes a family payer made, kept in the encrypted database under the kind `slot`; their mark is in the encrypted preferences. */
@Singleton
class RoomSlotCodes @Inject constructor(private val dao: PayDao, private val preferences: AutoDownloadPreferences) : SlotCodeStore {
    override suspend fun all(): List<String> = dao.slotCodes().map { it.code }

    override suspend fun add(code: String) = dao.putCode(com.nyx.nyxchat.data.local.database.entity.PayCodeEntity(KIND, code))

    override suspend fun remove(code: String) = dao.dropCode(KIND, code)

    override suspend fun clear() = dao.dropCodes(KIND)

    override var acceptedMark: String?
        get() = preferences.getString(KEY_ACCEPTED)?.takeIf { it.isNotEmpty() }
        set(value) = preferences.putString(KEY_ACCEPTED, value.orEmpty())

    private companion object {
        const val KEY_ACCEPTED = "pay_slots_accepted"
        const val KIND = "slot"
    }
}
