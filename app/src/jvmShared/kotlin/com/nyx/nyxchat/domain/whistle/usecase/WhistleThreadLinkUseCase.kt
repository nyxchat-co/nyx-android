package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.whistle.MailboxChatPin
import com.nyx.nyxchat.domain.whistle.WhistleTransport
import com.nyx.nyxchat.domain.whistle.model.WhistleLinkState
import com.nyx.nyxchat.domain.whistle.model.WhistleNotice
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.elapsedRealtimeMs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject

/**
 * What a whistle screen asks of the whistle's link (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"):
 * hold it open while a thread is on screen ([pin], [unpin]), ask Tor to start ahead of a first
 * report ([warmUp]), and say why a message has not left ([notice]). A conversation that is no
 * whistle has no link: the pin does nothing and the notice is always null.
 */
class WhistleThreadLinkUseCase internal constructor(
    private val transport: WhistleTransport,
    private val whistleRepository: WhistleRepository,
    private val mailboxPin: MailboxChatPin,
    private val clock: () -> Long,
    // The monotonic clock the link stamps [WhistleLinkState.WaitingForTor.sinceElapsedMs] with
    private val elapsedClock: () -> Long,
) {
    @Inject
    constructor(transport: WhistleTransport, whistleRepository: WhistleRepository, mailboxPin: MailboxChatPin) :
        this(transport, whistleRepository, mailboxPin, System::currentTimeMillis, ::elapsedRealtimeMs)

    /** Holds the link of [conversationId] open until the matching [unpin]. */
    fun pin(conversationId: String) = transport.pin(conversationId)

    fun unpin(conversationId: String) = transport.unpin(conversationId)

    /** Holds the mailbox link of [conversationId] while that chat is on screen; nothing for a chat with no mailbox. */
    fun pinChat(conversationId: String) = mailboxPin.pin(conversationId)

    fun unpinChat(conversationId: String) = mailboxPin.unpin(conversationId)

    /** Asks Tor to start, so the first report is not behind its bootstrap. */
    fun warmUp() = transport.warmUp()

    /**
     * The reason a message of [conversationId] waits, or null. A busy newsroom comes before Tor
     * because it is the one the source can do nothing about; both go when the thing they describe is over.
     *
     * A wait for Tor starts as [WhistleNotice.WaitingForTor] and turns stalled once it has lasted
     * [AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS] by the link's own clock, so a thread opened
     * after a long wait is stalled at once, and a wait that ends first never is.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun notice(conversationId: String): Flow<WhistleNotice?> = combine(
        transport.state(conversationId),
        whistleRepository.busyRetryAt(conversationId),
    ) { link, busyUntil -> link to busyUntil }
        .transformLatest { (link, busyUntil) ->
            when {
                busyUntil != null && busyUntil > clock() -> emit(WhistleNotice.Busy(busyUntil))
                link is WhistleLinkState.WaitingForTor -> {
                    val remaining = link.sinceElapsedMs + AppConstants.Whistle.WAITING_FOR_TOR_STALLED_MS - elapsedClock()
                    if (remaining > 0) {
                        emit(WhistleNotice.WaitingForTor(stalled = false))
                        delay(remaining)
                    }
                    emit(WhistleNotice.WaitingForTor(stalled = true))
                }
                else -> emit(null)
            }
        }.distinctUntilChanged()
}
