package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether what is owed from a DID of ours waits for that DID's own turn: at Maximum, when the DID it is written from is a
 * mailbox (`docs/protocols/mailboxes.md`, "Nothing on two mailboxes at once"), and at every level when it is a whistle
 * account's. Each has a link of its own so that the mediator cannot tell they belong to one person, so no pass that covers
 * several chats may write on, or dial, more than one of them. What is held leaves behind a frame the person causes in that
 * chat, or when that DID's own link authenticates.
 *
 * A linked device keeps a chat under the account's DID and writes it from a DID of its own under it, which is the mailbox
 * there: every question is about that one ([wireDidOf]).
 */
@Singleton
class MailboxHold internal constructor(
    private val speakingAs: suspend (String) -> String = { it },
    private val linkUp: (String) -> Boolean = { false },
    private val mailbox: suspend (String) -> Boolean = { false },
    private val closed: suspend (String) -> Boolean = { false },
    private val test: suspend (String) -> Boolean,
) {

    @Inject
    constructor(mode: MaxAnonymityMode, mailboxes: Lazy<MailboxDids>, devices: Lazy<DeviceReceiveDids>, links: Lazy<MailboxLinkState>, whistles: Lazy<WhistleDids>) : this(
        speakingAs = { did -> if (mode.isLevelChosen && mode.isOn()) devices.get().speakingAs(listOf(did)).firstOrNull() ?: did else did },
        linkUp = { did -> links.get().isUp(did) || whistles.get().isUp(did) },
        mailbox = { did -> mailboxes.get().isMailbox(did) },
        closed = { did -> mailboxes.get().isClosed(did) },
        test = { did -> (mode.isLevelChosen && mode.isOn() && mailboxes.get().isMailboxOrUnknown(did)) || whistles.get().isWhistleOrUnknown(did) },
    )

    /** The DID a frame of [ourDid] is written from. */
    suspend fun wireDidOf(ourDid: String): String = speakingAs(ourDid)

    suspend fun holds(ourDid: String): Boolean = test(wireDidOf(ourDid))

    /** Whether [ourDid] is a mailbox, whatever the level is. */
    suspend fun isMailbox(ourDid: String): Boolean = mailbox(ourDid)

    /** Whether [ourDid] is a mailbox that is closed: nothing goes on it any more. */
    suspend fun isClosedMailbox(ourDid: String): Boolean = closed(ourDid)

    /**
     * Whether what an event calls for may leave from [ourDid] now: nothing holds it, or its link is up, so nothing is
     * dialled and nothing else is touched.
     */
    suspend fun goesNow(ourDid: String): Boolean = !holds(ourDid) || linkUp(wireDidOf(ourDid))

    /**
     * Whether a pass may take what [ourDid] owes: with no [link], one that covers every chat, only what nothing holds;
     * with the link of a mailbox or a whistle account that came up, only what is written from it.
     */
    suspend fun takes(ourDid: String, link: String?): Boolean = if (link == null) !holds(ourDid) else ourDid == link || wireDidOf(ourDid) == link

    companion object {
        val None = MailboxHold { false }
    }
}
