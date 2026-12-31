package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.wake.MailboxActivity
import com.nyx.nyxchat.data.wake.MailboxDialer
import javax.inject.Inject
import javax.inject.Singleton

/** The [MailboxDialer] of [com.nyx.nyxchat.data.wake.MailboxScheduler]: it opens and closes the real mailbox links. */
@Singleton
class MailboxLinkDialer @Inject internal constructor(
    private val links: MailboxLinks,
    private val registry: MailboxRegistry,
) : MailboxDialer {

    override suspend fun mailboxes(): List<MailboxActivity> = registry.all().map { MailboxActivity(it.did, it.lastAuthAt, it.lastTrafficAt) }

    override suspend fun mailboxOf(wakeKey: String): String? = registry.byWakeKey(wakeKey)?.did

    override suspend fun dial(did: String): Boolean = links.dial(did)

    override suspend fun dialForHit(did: String): Boolean = links.dial(did, forHit = true)

    override fun isUp(did: String): Boolean = links.isUp(did)

    override fun hangUp(did: String) = links.hangUp(did)

    override fun ready(): Boolean = links.torReady()

    override suspend fun awaitReady() = links.awaitTor()

    override fun giveUp(did: String) = links.giveUp(did)
}
