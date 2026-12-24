package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.domain.pay.PayEpoch
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature

/**
 * The `pay` member of the session (`docs/protocols/pay.md`, "Refusal"): whether forwards are refused for want of a mark,
 * and the epoch (`YYYY-MM`) that was current by the mediator's clock when the connection opened. [aheadMs] is how far this
 * phone's clock ran ahead of that one then, null when the mediator did not say its time.
 */
data class MediatorPay(val enforce: Boolean, val epoch: String, val aheadMs: Long? = null) {
    /**
     * The month by the mediator's clock when this phone's says [now]: the one after [epoch] once its time has come, whatever
     * this phone's own clock says. Any other month is a phone clock that was set meanwhile, and so is one with no [aheadMs].
     */
    fun epochAt(now: Long): String {
        val next = PayEpoch.next(epoch)
        return if (aheadMs != null && PayEpoch.of(now - aheadMs) == next) next else epoch
    }
}

/**
 * The session the mediator hands one connection in the ACK of the AUTH that opened it
 * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). The mediator mints a new one for every
 * connection, a reconnect of the same DID included.
 *
 * @property nonce what every control frame on that connection carries back as `body.session`. It
 *   binds a frame to this connection, so [toString] leaves it out and no log line carries it.
 * @property features what the mediator serves on this connection. A name this app does not know is
 *   left out; `[]`, which the mediator 1.2.8 sends, gives the empty set.
 * @property vapid the mediator's VAPID public key, base64url of 65 bytes, which a UnifiedPush
 *   registration pins its endpoint to; null unless [features] lists [MediatorFeature.UNIFIED_PUSH]
 * @property minClient the oldest build of this app's platform whose forwards the mediator takes, a
 *   `u32`; `0` when it asks for none, or the ACK named none. The mediator never refuses the AUTH
 *   for it: it refuses forwards of a build below it, with a NACK of `update_required`.
 * @property recommendedClient the oldest build the mediator asks this platform to update to as a
 *   security update, a `u32`; `0` for none
 * @property latestClient the newest build the mediator announces for this platform, a `u32`; `0` for none
 */
data class MediatorSession(
    val nonce: String,
    val features: Set<MediatorFeature>,
    val minClient: Long = 0,
    val recommendedClient: Long = 0,
    val latestClient: Long = 0,
    val vapid: String? = null,
    val pay: MediatorPay? = null,
) {
    override fun toString(): String = "MediatorSession(features=${features.map { it.wire }}, minClient=$minClient, recommendedClient=$recommendedClient, latestClient=$latestClient, vapid=${if (vapid == null) "none" else "present"}, pay=${pay?.enforce})"
}
