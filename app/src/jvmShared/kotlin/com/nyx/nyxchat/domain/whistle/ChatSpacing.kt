package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.delay
import java.security.SecureRandom
import javax.inject.Inject
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * The wait between one chat and the next of an act on several (`docs/protocols/mailboxes.md`). At Maximum each chat has a
 * mailbox of its own, and a forward, a delete or a round of invites that went to all of them at once would tie them together
 * in time: each follows the one before it after a gap of 2 to 30 s ([catchUpGap]). Below Maximum there is no wait. What is
 * to be sent later is stored by the caller first, for every chat, so that an app that closes during a gap loses nothing.
 *
 * @param maximum whether the person chose Maximum
 * @param onMailbox whether a chat written from a DID of ours is on a mailbox of its own, and not on the main account
 */
class ChatSpacing(private val maximum: () -> Boolean, private val random: Random, private val onMailbox: suspend (String) -> Boolean = { true }) {

    @Inject
    constructor(mode: MaxAnonymityMode, mailboxes: MailboxHold) : this({ mode.isLevelChosen && mode.isOn() }, SecureRandom().asKotlinRandom(), mailboxes::holds)

    /** Whether an act on several chats is spread over time. */
    val isMaximum: Boolean get() = maximum()

    /** Waits before the next chat of one act. */
    suspend fun next() {
        if (maximum()) gap()
    }

    /** Waits one gap at every level: between two whistle accounts, which the mediator is never to see dial together. */
    suspend fun gap() {
        delay(drawGapMs())
    }

    /** The length of one gap, for a caller that counts the time already passed against it. */
    fun drawGapMs(): Long = catchUpGap(random)

    /**
     * Runs [turn] for each of [chats], one act on several. Below Maximum in their order with no wait. At Maximum the chats of
     * the main account go first, together; each chat on a mailbox then follows a gap after the turn before it ran, the first
     * of them too when anything went on the main account, which would otherwise be tied to it. [ourDidOf] is the DID a chat
     * is written from; one that is not known waits as a mailbox does. Once [stopped] says so, no further turn runs or is waited for.
     */
    suspend fun <T> inTurn(chats: List<T>, ourDidOf: suspend (T) -> String?, stopped: () -> Boolean = { false }, turn: suspend (T) -> Unit) {
        if (!maximum()) {
            for (chat in chats) if (!stopped()) turn(chat)
            return
        }
        val (mailboxes, main) = chats.partition { chat -> ourDidOf(chat)?.let { onMailbox(it) } ?: true }
        for (chat in main) if (!stopped()) turn(chat)
        for ((index, chat) in mailboxes.withIndex()) {
            if (stopped()) return
            if (index > 0 || main.isNotEmpty()) next()
            turn(chat)
        }
    }

    companion object {
        /** No wait, for a test or a build with no mailboxes. */
        val None = ChatSpacing({ false }, Random(0))
    }
}
