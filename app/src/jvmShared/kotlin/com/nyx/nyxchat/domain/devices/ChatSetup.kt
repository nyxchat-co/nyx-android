package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/** Why a chat takes no message on this linked device yet. */
enum class ChatSetup {
    /** A chat the link brought, with no DID of this device: it is written in on the main device. */
    NOT_SET_UP,

    /** A chat that waits: for its turn for a mailbox here, for the main device's list to name it, or for the mailbox's first hours. */
    BEING_SET_UP,
}

fun interface ChatSetups {

    /**
     * What keeps the person from writing in [conversationId] on this device, anew at each change: null on the main device and once the chat
     * works here, its DID named by the main device and a new mailbox's wait over. Below Maximum only a mailbox no list names yet keeps it.
     */
    fun observe(conversationId: String): Flow<ChatSetup?>

    /** The chats with such a reason, anew at each change: none of them is a target of a forward or a share, and none takes a call. */
    fun observeNotReady(): Flow<Set<String>> = flowOf(emptySet())

    /** The chats no call is offered in here: those not ready, and on a linked device at Maximum each whose DID here is no mailbox. */
    fun observeNoCall(): Flow<Set<String>> = observeNotReady()
}

class ObserveChatSetupUseCase @Inject constructor(private val setups: ChatSetups) {
    operator fun invoke(conversationId: String): Flow<ChatSetup?> = setups.observe(conversationId)

    fun notReady(): Flow<Set<String>> = setups.observeNotReady()

    fun noCall(): Flow<Set<String>> = setups.observeNoCall()
}
