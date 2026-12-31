package com.nyx.nyxchat.domain.whistle

import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Set around work the person did not ask for, to what caused it (`docs/protocols/mailboxes.md`): a frame or a session that
 * arrived, or a link that authenticated. At Maximum only the mailbox it came from may then be written, and only while its link
 * is up: none is dialled or woken. [mailbox] is null when it came from none, such as the main connection. What waits for no
 * link of its cause stays queued for its own.
 *
 * A coroutine launched in another scope takes on no reach.
 */
class MailboxReach private constructor(val mailbox: String?, private val bound: Boolean) : AbstractCoroutineContextElement(Key) {

    constructor(mailbox: String?) : this(mailbox, bound = true)

    companion object Key : CoroutineContext.Key<MailboxReach> {
        /** For work that is gated by rules of its own, such as a pass over an outbox or the making of a new mailbox. */
        val Unbound = MailboxReach(null, bound = false)

        /** What the work in hand is bound to, or null when nothing binds it. */
        suspend fun current(): MailboxReach? = currentCoroutineContext()[Key]?.takeIf { it.bound }
    }
}
