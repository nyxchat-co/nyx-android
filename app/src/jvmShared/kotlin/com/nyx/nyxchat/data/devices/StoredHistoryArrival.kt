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

    override val owed: Boolean get() = preferences.getString(OWED) != null

    override var ask: HistoryAsk?
        get() = preferences.getString(ASK)?.let { stored ->
            stored.substringBefore(' ').toLongOrNull()?.let { HistoryAsk(stored.substringAfter(' '), it) }
        }
        set(value) = if (value == null) preferences.removeValue(ASK) else preferences.saveString(ASK, "${value.atMs} ${value.id}")

    override fun markArrived() = preferences.removeValue(OWED)

    companion object {
        private const val OWED = "linked_history_owed"
        private const val ASK = "linked_history_ask"

        /** What a join that completes writes, null for a key that goes: the history of its account is owed, whatever came before. */
        internal val OF_A_NEW_JOIN = mapOf(OWED to "1", ASK to null)
    }
}
