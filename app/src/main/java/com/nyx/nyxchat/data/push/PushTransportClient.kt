package com.nyx.nyxchat.data.push

import org.json.JSONObject

/**
 * What a registration carries to the mediator for one transport: the `platform` and the members
 * that name this install to it. Neither a token nor an endpoint reaches a log line.
 */
sealed interface PushCredential {
    /** The `platform` of `push-register` and `push-unregister`. */
    val platform: String

    /** Adds this credential's members to a `push-register` body. */
    fun addTo(members: JSONObject)

    /** An FCM registration token. */
    class Fcm(private val token: String) : PushCredential {
        override val platform: String = PushTransportKind.FCM.wire

        override fun addTo(members: JSONObject) {
            members.put("token", token)
        }

        override fun toString(): String = "Fcm(<redacted>)"
    }

    /** A UnifiedPush endpoint with the receiver's WebPush keys, which the mediator seals its wake with. */
    class WebPush(private val endpoint: String, private val keys: WebPushKeys) : PushCredential {
        override val platform: String = PushTransportKind.UNIFIED_PUSH.wire

        override fun addTo(members: JSONObject) {
            members.put("endpoint", endpoint).put("p256dh", keys.p256dh).put("auth", keys.auth)
        }

        override fun toString(): String = "WebPush(<redacted>)"
    }
}

/**
 * One way of waking this phone, as [PushRegistrar] drives it: whether it can run, the credential a
 * registration carries, its replacement after a refusal, and the removal of everything it holds.
 * [FcmPushTransport] and [UnifiedPushTransport] are the two implementations, and the push state
 * says which one is selected ([PushState.transport]).
 *
 * Every call but [isAvailable] can contact a third party (Firebase) or the distributor app, so the
 * registrar makes them only for the selected transport after a PIN, and for the one that is not
 * selected only to delete what it holds. Constructing an implementation touches nothing.
 */
interface PushTransportClient {
    /** Which transport this is. */
    val kind: PushTransportKind

    /** Whether it can run on this build and device right now. Contacts no server. */
    fun isAvailable(): Boolean

    /** Whether it cannot run on this device and will not come back by itself; a passing outage is not that. */
    fun isGone(): Boolean = !isAvailable()

    /**
     * The credential a registration carries, obtained when there is none.
     *
     * @param vapid the mediator's VAPID public key of the current session; only UnifiedPush reads it
     * @throws Exception when none could be obtained; the registration then stays owed
     */
    suspend fun credential(vapid: String?): PushCredential

    /** A fresh credential, the answer to a `forbidden` or `invalid` registration. */
    suspend fun replace(vapid: String?): PushCredential

    /**
     * Deletes everything this transport holds of this install and records that nothing is left.
     * Does nothing when it holds nothing, so it never creates anything.
     *
     * @throws Exception when a deletion failed; the state then still says there is something to
     *   delete, and the next call tries again
     */
    suspend fun deleteAll()
}
