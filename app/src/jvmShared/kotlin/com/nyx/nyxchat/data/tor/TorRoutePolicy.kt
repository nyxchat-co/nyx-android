package com.nyx.nyxchat.data.tor

import javax.inject.Inject
import javax.inject.Singleton

/** Why a ladder is being made. */
enum class RouteTrigger {
    /** The first session of this process that is not only a wake pass: direct is tried again. */
    COLD_START,

    /** Any later session. */
    START,

    /** A session held only by the closed app's wake pass: it never spends its short budget on direct. */
    WAKE_ONLY,

    /** The default network changed. */
    NETWORK_CHANGED,

    /** Every route of the last round failed. */
    ROUND,
}

/**
 * Which routes to try, in order, and what is remembered about them. Pure but for the one bit of
 * [memory]: "direct was blocked and a bridge worked".
 *
 * With saved lines (or lines that cannot be read) the ladder is the bridge alone, for every trigger.
 * Without memory the ladder is direct, then the bridge. With memory it is the bridge, then direct, except on a cold start and on a network change,
 * where direct is tried first because the block may be gone, a network change only when direct was not judged blocked in the last 10 minutes.
 */
@Singleton
class TorRoutePolicy @Inject constructor(private val store: TorBridgeStore) {

    fun ladder(choice: TorBridgeChoice, trigger: RouteTrigger, directRecentlyBlocked: Boolean = false): List<TorBridgeSetting> {
        val bridge = choice.bridge
        if (choice.webtunnel != null || choice.unreadableLines) return listOf(bridge)
        val directFirst = !store.bridgeNeeded() || trigger == RouteTrigger.COLD_START || (trigger == RouteTrigger.NETWORK_CHANGED && !directRecentlyBlocked)
        return when {
            directFirst -> listOf(TorBridgeSetting.None, bridge)
            else -> listOf(bridge, TorBridgeSetting.None)
        }
    }

    /** [route] reached Ready; [directBlocked] says direct was judged blocked earlier in this round, without ever having been Ready. */
    fun onReady(route: TorBridgeSetting, directBlocked: Boolean) {
        when {
            route == TorBridgeSetting.None -> store.rememberBridgeNeeded(false)
            directBlocked -> store.rememberBridgeNeeded(true)
        }
    }

    fun forget() = store.rememberBridgeNeeded(false)
}
