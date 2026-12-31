package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.devices.HistoryArrival
import com.nyx.nyxchat.domain.devices.HistoryAsk
import javax.inject.Inject
import javax.inject.Singleton

/** [HistoryArrival] in the preferences, which a sign-out and a wipe clear and no backup carries. */
@Singleton
class StoredHistoryArrival @Inject constructor(
    private val preferences: UserPreferences,
) : HistoryArrival {

    override val arrived: Boolean get() = preferences.getLong(ARRIVED, 0) > 0

    override val comesByItself: Boolean get() = preferences.getString(BY_ITSELF) != null

    override var ask: HistoryAsk?
        get() = preferences.getString(ASK)?.let { stored ->
            stored.substringBefore(' ').toLongOrNull()?.let { HistoryAsk(stored.substringAfter(' '), it) }
        }
        set(value) = if (value == null) preferences.removeValue(ASK) else preferences.saveString(ASK, "${value.atMs} ${value.id}")

    override fun markArrived() = preferences.saveLong(ARRIVED, 1)

    companion object {
        private const val ARRIVED = "linked_history_arrived"
        private const val ASK = "linked_history_ask"

        private const val BY_ITSELF = "linked_history_by_itself"

        /** What a join that completes writes, null for a key that goes: the history of its account is owed, whatever came before. */
        internal val OF_A_NEW_JOIN = mapOf(ARRIVED to null, ASK to null, BY_ITSELF to "1")
    }
}
