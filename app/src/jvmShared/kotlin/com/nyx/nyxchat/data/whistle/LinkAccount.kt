package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.navia.NaviaManager

/** What a [WhistleLink] serves: a whistle (`docs/protocols/whistles.md`) or a mailbox (`docs/protocols/mailboxes.md`). */
enum class LinkKind(val idleCloseMs: Long) {
    WHISTLE(AppConstants.Whistle.LINK_IDLE_CLOSE_MS),
    MAILBOX(AppConstants.Mailbox.LINK_IDLE_CLOSE_MS),
}

/** What a link reads and writes in the registry of its account. */
interface LinkAccount {
    val kind: LinkKind

    /** Whether the mediator has accepted this account's AUTH before: it then asks for the lower proof-of-work cost. */
    suspend fun established(did: String): Boolean

    /** Records that the mediator accepted the AUTH of [did] ([established] true), or asked for the full proof of work again (false). */
    suspend fun setEstablished(did: String, established: Boolean)

    /** The restore count the AUTH of [did] carries, or null when it carries none. */
    suspend fun gen(did: String): Int?
}

/** The whistle registry, which is Navia's `whistle_accounts` category: no restore count. */
internal class WhistleAccount(private val navia: NaviaManager) : LinkAccount {
    override val kind: LinkKind = LinkKind.WHISTLE

    override suspend fun established(did: String): Boolean = navia.whistleEstablished(did)

    override suspend fun setEstablished(did: String, established: Boolean) = navia.setWhistleEstablished(did, established)

    override suspend fun gen(did: String): Int? = null
}
