package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.security.MonotonicClock
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.devices.LinkClock
import com.nyx.nyxchat.domain.devices.PendingLink
import com.nyx.nyxchat.domain.devices.PendingLinkStore
import javax.inject.Inject
import javax.inject.Singleton

/** [JoinMarker] in the preferences, which open before the PIN. */
@Singleton
class PreferenceJoinMarker @Inject constructor(private val preferences: UserPreferences) : JoinMarker {

    override fun stage(): JoinStage? {
        val stored = preferences.getString(KEY)
        return JoinStage.entries.firstOrNull { it.name == stored }
    }

    override fun mark(stage: JoinStage): Boolean = preferences.commitString(KEY, stage.name)

    override fun clear(): Boolean = preferences.getString(KEY) == null || preferences.commitString(KEY, null)

    // What an account before this one left would say that the history is here
    override fun finish(): Boolean = preferences.commitString(KEY, null, forgotten = StoredHistoryArrival.KEYS)

    private companion object {
        const val KEY = "join_pending"
    }
}

/** [PendingLinkStore] in the preferences: the id is the nonce of a link code, which names nobody. */
@Singleton
class PreferencePendingLink @Inject constructor(private val preferences: UserPreferences) : PendingLinkStore {

    override fun get(): PendingLink? {
        val parts = preferences.getString(KEY)?.split(SEPARATOR) ?: return null
        return PendingLink(parts.first(), atMaximum = MAXIMUM in parts, sent = SENT in parts)
    }

    override fun put(link: PendingLink): Boolean = preferences.commitString(KEY, listOfNotNull(link.ownDeviceId, MAXIMUM.takeIf { link.atMaximum }, SENT.takeIf { link.sent }).joinToString(SEPARATOR))

    override fun clear() {
        if (preferences.getString(KEY) != null) preferences.commitString(KEY, null)
    }

    private companion object {
        const val KEY = "link_pending"
        const val SEPARATOR = " "
        const val MAXIMUM = "maximum"
        const val SENT = "sent"
    }
}

@Singleton
class MonotonicLinkClock @Inject constructor(private val clock: MonotonicClock) : LinkClock {
    override fun elapsedMs(): Long = clock.elapsedRealtimeMs()
}
