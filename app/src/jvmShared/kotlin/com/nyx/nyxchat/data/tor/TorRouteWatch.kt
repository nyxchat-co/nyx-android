package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.constants.AppConstants

/**
 * One attempt: one client session on one route. It watches the status and a clock that runs only
 * while the phone is online and the client awake, and says whether the route is blocked. No
 * coroutines, no Android: the controller feeds it.
 *
 * Blocked means not Ready, past [AppConstants.Tor.ROUTE_MIN_MS], and either Arti has named a stall
 * for [AppConstants.Tor.STALL_CONFIRM_MS], or no bootstrap progress for the route's own limit.
 * [patience] multiplies every window. A wrong clock is never a verdict: no route fixes it. A status
 * that leaves Ready opens a new window, and from the first Ready on every window is
 * [AppConstants.Tor.AFTER_READY_PATIENCE] times longer.
 */
class TorRouteWatch(private val route: TorBridgeSetting, var patience: Int = 1) {
    private var ready = false
    private var activeMs = 0L
    private var sinceProgressMs = 0L
    private var stallMs = 0L
    private var bestPercent = -1
    private var stallCode: String? = null

    /** What judged the route blocked: `code` or `no_progress`; null while it is not. */
    var trigger: String? = null
        private set

    /** Whether this attempt has been Ready at all. */
    var hasBeenReady = false
        private set

    private val factor get() = if (hasBeenReady) patience * AppConstants.Tor.AFTER_READY_PATIENCE else patience

    val activeSeconds: Long get() = activeMs / 1000

    val isBlocked: Boolean get() = trigger != null

    fun onStatus(status: TorStatus) {
        when (status) {
            TorStatus.Ready -> {
                ready = true
                hasBeenReady = true
                stallCode = null
            }
            is TorStatus.Bootstrapping -> {
                reopenAfterReady()
                stallCode = null
                stallMs = 0
                if (status.percent > bestPercent) {
                    bestPercent = status.percent
                    sinceProgressMs = 0
                }
            }
            is TorStatus.Failed -> {
                reopenAfterReady()
                if (stallCode == null) stallMs = 0
                stallCode = status.reason
            }
            TorStatus.Off -> Unit
        }
    }

    /** [elapsedMs] passes; it counts only while [online] and not [asleep]. */
    fun tick(elapsedMs: Long, online: Boolean, asleep: Boolean) {
        if (ready || !online || asleep) return
        activeMs += elapsedMs
        sinceProgressMs += elapsedMs
        if (stallCode != null) stallMs += elapsedMs
        trigger = verdict()
    }

    /**
     * The phone came back online: the time counted without a network says nothing about this one, so
     * the clocks start over. A stall Arti still names stays, as the status flow does not deliver the
     * same value twice.
     */
    fun restartWindow() {
        activeMs = 0
        sinceProgressMs = 0
        stallMs = 0
        trigger = null
    }

    private fun reopenAfterReady() {
        if (!ready) return
        ready = false
        activeMs = 0
        sinceProgressMs = 0
        stallMs = 0
        bestPercent = -1
        trigger = null
    }

    private fun verdict(): String? {
        val code = stallCode
        if (code == CLOCK_SKEWED || activeMs < AppConstants.Tor.ROUTE_MIN_MS * factor) return null
        return when {
            code in STALL_CODES && stallMs >= AppConstants.Tor.STALL_CONFIRM_MS * factor -> "code"
            sinceProgressMs >= noProgressMs() * factor -> "no_progress"
            else -> null
        }
    }

    private fun noProgressMs() = when (route) {
        TorBridgeSetting.None -> AppConstants.Tor.NO_PROGRESS_DIRECT_MS
        is TorBridgeSetting.Webtunnel, TorBridgeSetting.Unreadable -> AppConstants.Tor.NO_PROGRESS_WEBTUNNEL_MS
        TorBridgeSetting.Snowflake -> AppConstants.Tor.NO_PROGRESS_SNOWFLAKE_MS
    }

    private companion object {
        const val CLOCK_SKEWED = "clock_skewed"
        val STALL_CODES = setOf("offline", "filtered", "cant_reach_tor", "cant_bootstrap", "blocked", "bootstrap_failed")
    }
}
