package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.devices.HistoryArrival
import javax.inject.Inject
import javax.inject.Singleton

/** [HistoryArrival] in the preferences, which a sign-out and a wipe clear and no backup carries. */
@Singleton
class StoredHistoryArrival @Inject constructor(
    private val preferences: UserPreferences,
) : HistoryArrival {

    override val arrived: Boolean get() = preferences.getLong(ARRIVED, 0) > 0

    override var askedAtMs: Long?
        get() = preferences.getLong(ASKED_AT, 0).takeIf { it > 0 }
        set(value) = if (value == null) preferences.removeValue(ASKED_AT) else preferences.saveLong(ASKED_AT, value)

    override fun markArrived() = preferences.saveLong(ARRIVED, 1)

    override fun owe() {
        preferences.removeValue(ARRIVED)
        preferences.removeValue(ASKED_AT)
    }

    private companion object {
        const val ARRIVED = "linked_history_arrived"
        const val ASKED_AT = "linked_history_asked_at"
    }
}
