package com.nyx.nyxchat.domain.sync

/** Takes the body of a `navia/1.0/sync` frame (protocol 7.7) that came from [fromDid] to our link DID [toDid]. */
interface SyncFrameApplier {
    /** [via] is the DID of the device the frame came through, when that is not [fromDid] itself. */
    suspend fun apply(fromDid: String, toDid: String, body: Any?, via: String? = null)
}

/**
 * Looks at a decrypted chat message for a stale or missing `dl` tag (protocol 7.6) and, on the main device, relays it.
 * `newCall` says that the message started a group call not known here, which is when the sender's list may not wait.
 */
fun interface StaleListHandler {
    suspend fun handleMessage(message: String, newCall: Boolean, tookAway: Boolean)
}
