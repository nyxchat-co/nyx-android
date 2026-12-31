package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.sync.PairDials
import com.nyx.nyxchat.data.wake.MailboxScheduler
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.whistle.MailboxChatPin
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** [MailboxChatPin] over the mailbox registry: the chat on screen holds its mailbox's link and is the scheduler's pinned chat. */
@Singleton
class MailboxChatPins @Inject internal constructor(
    private val registry: MailboxRegistry,
    private val links: MailboxLinks,
    private val scheduler: MailboxScheduler,
    @WebSocketScope private val scope: CoroutineScope,
    private val dials: PairDials = PairDials(),
) : MailboxChatPin {

    // One at a time, in the order asked: an unpin must not overtake the pin it follows
    private val order = Mutex()

    override fun pin(conversationId: String) {
        scope.launch {
            order.withLock {
                val did = mailboxOf(conversationId) ?: return@launch
                // Marked before the dial, and only for a link that is down: one that is up brings no link-up the mark could answer
                if (!links.isUp(did)) dials.opening(did)
                links.pin(did)
                scheduler.pin(did)
                // The dial is over: a link that comes up later was not dialled by the opening
                if (!links.isUp(did)) dials.closed(did)
            }
        }
    }

    override fun unpin(conversationId: String) {
        scope.launch {
            order.withLock {
                val did = mailboxOf(conversationId) ?: return@launch
                dials.closed(did)
                links.unpin(did)
                scheduler.unpin(did)
            }
        }
    }

    private suspend fun mailboxOf(conversationId: String): String? = try {
        registry.forConversation(conversationId)?.did
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The mailbox of a chat was not read (${e.javaClass.simpleName})")
        null
    }

    private companion object {
        const val TAG = "MailboxChatPins"
    }
}
