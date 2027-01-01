package com.nyx.nyxchat.data.wake

/**
 * What the scheduler knows of one mailbox of this phone: when its link last came up and when it last carried a frame, epoch
 * milliseconds, and whether it [owes] something the person did since it last came up. With [first] it has yet to write its first
 * frame and may now, on a link-up the sweep dials: the sweep takes it also while its link is up.
 */
data class MailboxActivity(val did: String, val lastConnectedAtMs: Long, val lastTrafficAtMs: Long, val owes: Boolean = false, val first: Boolean = false)

/**
 * How [MailboxScheduler] brings a mailbox link up and down. The mailbox links implement it
 * (`MailboxLinks`); the scheduler never opens a socket itself, and a test hands in a fake.
 */
interface MailboxDialer {
    /** Every mailbox of this phone. */
    suspend fun mailboxes(): List<MailboxActivity>

    /** The DID of the mailbox whose wake key is [wakeKey], or null. */
    suspend fun mailboxOf(wakeKey: String): String?

    /** Brings the link of [did] up, if it is not, and returns once it is authenticated; false when it could not be. */
    suspend fun dial(did: String): Boolean

    /** As [dial], for the sweep: only the link-up it brings carries a report of this device's keys. */
    suspend fun dialForSweep(did: String): Boolean = dial(did)

    /** As [dial], for a wake-log hit: it may dial in the background while the stay-connected service runs. */
    suspend fun dialForHit(did: String): Boolean = dial(did)

    /** Whether the link of [did] is authenticated now. */
    fun isUp(did: String): Boolean

    /** Closes the link of [did] once what it has in flight is done. */
    fun hangUp(did: String)

    /** Whether a link can be dialled now, which it cannot while Tor is down; asked, Tor is started. */
    fun ready(): Boolean = true

    /** Returns once [ready]. */
    suspend fun awaitReady() = Unit

    /** Nothing waits for the link of [did] any more: a dial that did not come up is not made again by itself. */
    fun giveUp(did: String) = Unit
}
