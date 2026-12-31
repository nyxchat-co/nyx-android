package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.wake.MailboxActivity
import com.nyx.nyxchat.data.wake.MailboxDialer
import com.nyx.nyxchat.domain.storage.StorageClock
import javax.inject.Inject
import javax.inject.Singleton

/** The [MailboxDialer] of [com.nyx.nyxchat.data.wake.MailboxScheduler]: it opens and closes the real mailbox links. */
@Singleton
class MailboxLinkDialer @Inject internal constructor(
    private val links: MailboxLinks,
    private val registry: MailboxRegistry,
    private val clock: StorageClock,
) : MailboxDialer {

    override suspend fun mailboxes(): List<MailboxActivity> {
        val owing = registry.owing(clock.nowMillis())
        return registry.all().map { MailboxActivity(it.did, it.lastAuthAt, it.lastTrafficAt, owes = it.did in owing) }
    }

    override suspend fun mailboxOf(wakeKey: String): String? = registry.byWakeKey(wakeKey)?.did

    override suspend fun dial(did: String): Boolean = links.dial(did)

    override suspend fun dialForHit(did: String): Boolean = links.dial(did, forHit = true)

    override fun isUp(did: String): Boolean = links.isUp(did)

    override fun hangUp(did: String) = links.hangUp(did)

    override fun ready(): Boolean = links.torReady()

    override suspend fun awaitReady() = links.awaitTor()

    override fun giveUp(did: String) = links.giveUp(did)
}
