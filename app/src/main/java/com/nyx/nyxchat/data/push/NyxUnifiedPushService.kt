package com.nyx.nyxchat.data.push

import dagger.hilt.android.AndroidEntryPoint
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import javax.inject.Inject

/**
 * The UnifiedPush twin of [NyxMessagingService] (`docs/protocols/push.md`, "What a woken app does"): the connector binds
 * it, in a process the user may not have unlocked, for a wake, for a new endpoint and for a
 * distributor that was removed. Not exported; the manifest gives it
 * `org.unifiedpush.android.connector.PUSH_EVENT`, which only the connector's own receiver sends.
 *
 * It hands each event to [PushWakeHandler] and does nothing else: no dial, no socket, no Room, no
 * Navia, no SQLCipher, and no key but the device push key. What it injects is a root of
 * `PrePinInjectionGraphTest`, and `KeyFreeProcessStartTest` runs it on a closed KeyGate. The
 * connector calls it on the main thread; each call does one Keystore open and one small file read,
 * as the push state and the device push key need, and none throws.
 *
 * With [UnifiedPushGateway] this is the only code in the app that names the connector.
 */
@AndroidEntryPoint
class NyxUnifiedPushService : PushService() {
    @Inject
    lateinit var wakeHandler: PushWakeHandler

    override fun onMessage(message: PushMessage, instance: String) {
        wakeHandler.onUnifiedPushMessage(message.content, message.decrypted)
    }

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        // A temporary endpoint, one a fallback distributor hands out while the chosen one is
        // unavailable, is recorded like any other; the chosen one's own endpoint replaces it.
        wakeHandler.onNewEndpoint(endpoint.url, endpoint.pubKeySet?.pubKey, endpoint.pubKeySet?.auth)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        wakeHandler.onUnifiedPushRegistrationFailed()
    }

    override fun onUnregistered(instance: String) {
        wakeHandler.onDistributorLost()
    }
}
