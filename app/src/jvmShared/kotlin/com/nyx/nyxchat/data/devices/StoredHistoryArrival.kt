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

    override var ask: HistoryAsk?
        get() = preferences.getString(ASK)?.let { stored ->
            stored.substringBefore(' ').toLongOrNull()?.let { HistoryAsk(stored.substringAfter(' '), it) }
        }
        set(value) = if (value == null) preferences.removeValue(ASK) else preferences.saveString(ASK, "${value.atMs} ${value.id}")

    override fun markArrived() = preferences.saveLong(ARRIVED, 1)

    override fun owe() {
        preferences.removeValue(ARRIVED)
        preferences.removeValue(ASK)
    }

    private companion object {
        const val ARRIVED = "linked_history_arrived"
        const val ASK = "linked_history_ask"
    }
}
