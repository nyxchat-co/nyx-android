package com.nyx.nyxchat.data.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * The entry point of background delivery (`docs/protocols/push.md`, "What a woken app does"): FCM starts it,
 * in a process the user may not have unlocked, for a wake, for wakes it dropped, and for a new
 * token. Not exported; the manifest gives it `com.google.firebase.MESSAGING_EVENT`.
 *
 * It hands each event to [PushWakeHandler] and does nothing else: no dial, no socket, no Room, no
 * Navia, no SQLCipher, and no key but the device push key, which needs no PIN. What it injects is a
 * root of `PrePinInjectionGraphTest`, and `KeyFreeProcessStartTest` runs it on a closed KeyGate.
 * A ring wake reaches [com.nyx.nyxchat.data.call.RingWakeHandler], which raises the generic ring from memory alone.
 */
@AndroidEntryPoint
class NyxMessagingService : FirebaseMessagingService() {
    @Inject
    lateinit var wakeHandler: PushWakeHandler

    override fun onMessageReceived(message: RemoteMessage) {
        wakeHandler.onMessage(message.data, message.sentTime, message.priority == RemoteMessage.PRIORITY_HIGH)
    }

    override fun onDeletedMessages() {
        wakeHandler.onDeletedMessages()
    }

    override fun onNewToken(token: String) {
        wakeHandler.onNewToken(token)
    }
}
