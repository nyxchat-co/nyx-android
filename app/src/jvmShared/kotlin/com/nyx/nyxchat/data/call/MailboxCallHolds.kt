package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.data.whistle.MailboxLinks
import kotlinx.coroutines.CancellationException

/**
 * Keeps the mailbox links a call needs up from its start to the end of its last signal and TURN release going out.
 * It follows the set the call state names, so a ring that has no peer yet holds nothing, and a main-account call never
 * dials a mailbox. [MailboxLinks] is touched only when the set changes, never for an empty one.
 */
internal class MailboxCallHolds(private val mailboxes: dagger.Lazy<MailboxLinks>) {
    private val held = HashSet<String>()

    suspend fun follow(wanted: Set<String>) {
        (held - wanted).forEach {
            held -= it
            mailboxes.get().unpinForCall(it)
        }
        for (did in wanted - held) {
            // Only a DID the registry knows as a mailbox gets a link; an unknown one stays on the warning's side of the lookup
            val known = try {
                mailboxes.get().owns(did)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!known) continue
            held += did
            mailboxes.get().pinForCall(did)
        }
    }
}
