package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.attachments.transfer.HeldDownloads
import com.nyx.nyxchat.data.attachments.transfer.WhistleTransfers
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.sync.PairDials
import com.nyx.nyxchat.data.sync.PairPacing
import com.nyx.nyxchat.data.wake.MailboxActivity
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.domain.devices.OwedCloses
import com.nyx.nyxchat.domain.storage.StorageClock
import javax.inject.Inject
import javax.inject.Singleton

/** The [MailboxDialer] of [com.nyx.nyxchat.data.wake.MailboxScheduler]: it opens and closes the real mailbox links. */
@Singleton
class MailboxLinkDialer @Inject internal constructor(
    private val links: MailboxLinks,
    private val registry: MailboxRegistry,
    private val clock: StorageClock,
    private val wake: WakeTagStore,
    private val downloads: HeldDownloads,
    private val dials: PairDials = PairDials(),
    private val pacing: dagger.Lazy<PairPacing>? = null,
    private val waits: dagger.Lazy<NewMailboxWait>? = null,
    private val transfers: dagger.Lazy<WhistleTransfers>? = null,
    private val closes: dagger.Lazy<OwedCloses>? = null,
) : MailboxDialer {

    override suspend fun mailboxes(): List<MailboxActivity> {
        val owing = registry.owing(clock.nowMillis(), downloads::held)
        // A hit whose link has not come up since is owed too: the sweep tries it again, also after a new start
        val hit = wake.read().pending
        val pacing = pacing?.get()
        val pairs = pacing?.pairs().orEmpty()
        val held = pacing?.holdsDial() == true
        // A new mailbox whose wait is over writes on a link-up of the sweep's
        val unwritten = unwritten()
        val closing = closes?.get()?.dueMailboxes().orEmpty()
        return registry.all().filterNot { held && it.did in pairs }.map {
            val owes = it.did in owing ||
                it.did in unwritten ||
                it.did in closing ||
                (hit.isNotEmpty() && WakeSlot.id(it.wakeKey) in hit) ||
                (it.did in pairs && pacing?.owesReport(it.lastAuthAt) == true)
            MailboxActivity(it.did, it.lastAuthAt, it.lastTrafficAt, owes, first = it.did in unwritten && !busy(it.did))
        }
    }

    override suspend fun mailboxOf(wakeKey: String): String? = registry.byWakeKey(wakeKey)?.did

    override suspend fun dial(did: String): Boolean = links.dial(did)

    /**
     * Marked before the dial, and only for a link that is down: one that is up brings no link-up the mark could answer. A new
     * mailbox whose wait is over has written nothing, on this link either, so its socket is taken away first. Not under a call or
     * a transfer of its chat, which keep the link for a later turn.
     */
    override suspend fun dialForSweep(did: String): Boolean {
        if (links.isUp(did)) {
            if (did !in unwritten() || busy(did)) return true
            links.drop(did)
        }
        dials.sweeping(did)
        return links.dial(did).also { if (!it) dials.sweepFailed(did) }
    }

    /** A hit of a link pair waits while the app leaves the pairs alone ([PairPacing]). */
    override suspend fun dialForHit(did: String): Boolean {
        val pacing = pacing?.get()
        if (pacing?.holdsDial() == true && did in pacing.pairs()) return false
        return links.dial(did, forHit = true)
    }

    private suspend fun unwritten(): Set<String> = waits?.get()?.over().orEmpty()

    private suspend fun busy(did: String): Boolean = links.isInCall(did) || transfers?.get()?.isTransferring(did) == true

    override fun isUp(did: String): Boolean = links.isUp(did)

    override fun hangUp(did: String) = links.hangUp(did)

    override fun ready(): Boolean = links.torReady()

    override suspend fun awaitReady() = links.awaitTor()

    override fun giveUp(did: String) = links.giveUp(did)
}
