package com.nyx.nyxchat.data.websocket

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.websocket.WebSocketManager.Companion.TAG
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.UpdateRequired
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Whether the mediator refuses this build's forwards, and the probe that finds out when it stops.
 *
 * [state] is set when the session of an authenticated connection asks for a build above
 * [buildNumber] and when a forward is NACKed `update_required`. It is cleared by a connection whose
 * session does not ask, by the next forward the mediator answers with an ACK or a NACK of another
 * code ([noteForwardOutcomes]), and by [clear]. [softUpdate] is the newer build the session
 * announces while the mediator still takes this one; it is kept across socket drops and cleared by
 * [clear]. While it is set the composer is disabled, so no
 * send would ask the mediator again: [startProbe] does it every 30 s. The mediator checks
 * `min_client` on every forward against a value it re-reads about every 30 s, so a lowered one frees
 * the held sends within the interval, with no reconnect.
 *
 * @param isConnected whether a connection is authenticated
 * @param isWanted whether a connection is wanted at all
 * @param minClientOfSession the `min_client` of the current connection's session, or null
 * @param sendProbe sends one routed frame and notes the answer to it ([noteForwardOutcomes])
 */
internal class UpdateRequiredGate(
    private val scope: CoroutineScope,
    private val userPreferences: UserPreferences,
    private val naviaManager: NaviaManager,
    private val mediatorOrigin: MediatorOriginConfig,
    private val buildNumber: Long,
    private val isConnected: () -> Boolean,
    private val isWanted: () -> Boolean,
    private val minClientOfSession: () -> Long?,
    private val sendProbe: suspend (RoutedFrame) -> Unit,
) {
    private val _state = MutableStateFlow<UpdateRequired?>(null)

    /** Why the mediator refuses this build's forwards, or null when it does not. */
    val state: StateFlow<UpdateRequired?> = _state.asStateFlow()

    private val _softUpdate = MutableStateFlow<SoftUpdate?>(null)

    /** The newer build the last authenticated session announced, or null when it announced none. */
    val softUpdate: StateFlow<SoftUpdate?> = _softUpdate.asStateFlow()

    /** When [state] was last raised, or its probe last claimed ([claimProbe]), in epoch milliseconds. */
    private val probedAt = AtomicLong(0L)

    private var probeJob: Job? = null

    /**
     * Whether a send may go to the mediator now although [state] is set: true when it is not set,
     * and, while it is, for one caller per [AppConstants.Mediator.UPDATE_REQUIRED_PROBE_INTERVAL_MS]
     * after it was raised or last probed. A probe the mediator ACKs clears [state]
     * ([noteForwardOutcomes]); one it NACKs raises it again and holds the sends for another interval.
     */
    fun claimProbe(now: Long = System.currentTimeMillis()): Boolean {
        if (_state.value == null) return true
        val last = probedAt.get()
        return now - last >= AppConstants.Mediator.UPDATE_REQUIRED_PROBE_INTERVAL_MS && probedAt.compareAndSet(last, now)
    }

    /**
     * The connection authenticated, and its session asked for [minClient] (null when it named none,
     * as from a mediator before the mediator 1.2.8). A connection that asks for a newer build than
     * this one says so here, before the first forward is refused. [recommendedClient] and
     * [latestClient] (0 for none) set [softUpdate].
     */
    fun onAuthenticated(minClient: Long?, recommendedClient: Long = 0, latestClient: Long = 0) {
        probedAt.set(System.currentTimeMillis())
        _state.value = minClient?.takeIf { it > buildNumber }?.let { UpdateRequired(it) }
        _softUpdate.value = SoftUpdate.of(buildNumber, recommendedClient, latestClient)
        if (_state.value != null) startProbe()
    }

    /**
     * Moves [state] by what the mediator answered the forwards of a send: a NACK of
     * `update_required` raises it, naming the `min_client` of the connection's session when the
     * session named one. The mediator checks `min_client` before anything else about a forward, so
     * an ACK, or a NACK with any other code, means it takes this build's forwards, and the state
     * clears.
     */
    fun noteForwardOutcomes(outcomes: List<AckResult>) {
        if (outcomes.any { it is AckResult.Nacked && it.code == NackCode.UPDATE_REQUIRED }) {
            val minClient = minClientOfSession()?.takeIf { it > 0 }
            probedAt.set(System.currentTimeMillis())
            _state.value = UpdateRequired(minClient)
            startProbe()
            Logger.w(TAG, "The mediator refuses this build's forwards - an update is required")
        } else if (outcomes.any { it is AckResult.Acked || it is AckResult.Nacked }) {
            _state.value = null
        }
    }

    /** The session ended: the states and the probe go with it. */
    fun clear() {
        _state.value = null
        _softUpdate.value = null
        synchronized(this) {
            probeJob?.cancel()
            probeJob = null
        }
    }

    /**
     * Starts the release probe unless one is running: every
     * [AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS], while [state] is set, it
     * sends the probe on the authenticated connection, if there is one. The probe outlives a dropped
     * socket, waiting for the next, and ends when the state clears; [clear] cancels it.
     */
    private fun startProbe() {
        synchronized(this) {
            if (probeJob?.isActive == true) return
            probeJob = scope.launch(CoroutineName("ws-update-probe")) {
                while (_state.value != null) {
                    delay(AppConstants.Mediator.UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS)
                    if (_state.value != null && isConnected()) {
                        // The sends' own probe waits another interval after this one
                        probedAt.set(System.currentTimeMillis())
                        probe()
                    }
                }
            }
        }
    }

    /**
     * Sends the connection's release probe: a trust-ping forward from the probe DID to itself
     * ([probeDid]), which the mediator checks against `min_client` like any forward, before it
     * looks at the recipient. Its answer moves [state] ([noteForwardOutcomes]): an ACK, or a NACK
     * of another code (`gone`, as the probe DID is not advertised), releases the held sends; a NACK
     * of `update_required` renews the hold. A probe that cannot be packed or sent proves nothing
     * and is skipped.
     */
    private suspend fun probe() {
        try {
            if (!isWanted()) return
            val did = probeDid() ?: return
            val ping = JSONObject().apply {
                put("id", UUID.randomUUID().toString())
                put("type", TRUST_PING_TYPE)
                put("from", did)
                put("to", JSONArray().put(did))
                put("body", JSONObject().put("response_requested", false))
            }
            sendProbe(naviaManager.packSelfProbeIfOpen(ping.toString(), did))
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            Logger.d(TAG, "Update probe skipped: Navia is closed")
        } catch (e: Exception) {
            // The scope has no exception handler, so an escaping exception would end the process.
            // Type only: a throwable skips the Logger sanitiser.
            Logger.w(TAG, "Update probe failed (${e.javaClass.simpleName})")
        }
    }

    /**
     * The DID the release probe is sent to: one of ours, minted once the way a conversation DID is,
     * with the mediator's origin as its service endpoint and its DID as the routing key, so Navia
     * can pack a forward for it ([NaviaManager.packSelfProbeIfOpen]). The socket DID cannot serve:
     * it names the auth URL and no routing key. Never advertised, so the mediator holds nothing for
     * it. Null when the build has no mediator origin, or Navia made no DID.
     */
    private suspend fun probeDid(): String? {
        userPreferences.getString(KEY_UPDATE_PROBE_DID)?.let { return it }
        val origin = mediatorOrigin.origin ?: return null
        val did = naviaManager.generateDid(origin, listOf(BuildConfig.FIXED_MEDIATOR_DID)) ?: return null
        userPreferences.saveString(KEY_UPDATE_PROBE_DID, did)
        return did
    }

    companion object {
        const val KEY_UPDATE_PROBE_DID = "update_probe_did"

        private const val TRUST_PING_TYPE = "https://didcomm.org/trust-ping/2.0/ping"
    }
}
