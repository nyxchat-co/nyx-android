package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts Tor when the person answers a ring, while the PIN is still being typed, so the dial that follows the PIN finds it
 * running (`docs/protocols/calls.md`, "State machine"). Only the client starts: no port is opened, so the mediator hears
 * nothing before the PIN, and nothing here needs a key or the database. A ring that nobody answered never gets here.
 */
@Singleton
class RingTorWarmup @Inject constructor(
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val route: MediatorRouteStore,
) {
    suspend fun start() {
        if (!route.isTor) return
        try {
            tor.start(bridges::choice, TorHold.RING)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The dial after the PIN starts it again
            Logger.w(TAG, "Tor was not started for a ring (${e.javaClass.simpleName})")
        }
    }

    suspend fun end() = tor.release(TorHold.RING)

    private companion object {
        const val TAG = "RingTorWarmup"
    }
}
