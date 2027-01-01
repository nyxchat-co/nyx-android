package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/** Why a chat takes no message on this linked device yet. */
enum class ChatSetup {
    /** A chat with no DID of this device that nothing is being done for: it is written in on the main device. */
    NOT_SET_UP,

    /** A chat that waits: for its turn for a mailbox here, for the main device's list to name it, or for the mailbox's first hours. */
    BEING_SET_UP,

    /** The person asked for the chat a moment ago, and the main device has yet to answer. */
    SETTING_UP,

    /** Asked for, and no answer in the time an open main device takes: it answers once it is opened. */
    WAITING_FOR_MAIN,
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

    /** Whether a chat can be asked for here: on a linked device at Maximum whose link pair is a mailbox and whose main device keeps reports. */
    suspend fun offersAsk(): Boolean = false

    /** The person wants [conversationId] to work on this device now. False when nothing could be done for it: then nothing says it was asked. */
    suspend fun ask(conversationId: String): Boolean = false

    /**
     * Whether the person has closed the word on [conversationId] that offers it ([offer]) or the one that only explains it, after which
     * that one does not come up by itself. The two are kept apart.
     */
    suspend fun isShown(conversationId: String, offer: Boolean): Boolean = true

    suspend fun shown(conversationId: String, offer: Boolean) = Unit
}

class ObserveChatSetupUseCase @Inject constructor(private val setups: ChatSetups) {
    operator fun invoke(conversationId: String): Flow<ChatSetup?> = setups.observe(conversationId)

    fun notReady(): Flow<Set<String>> = setups.observeNotReady()

    fun noCall(): Flow<Set<String>> = setups.observeNoCall()

    suspend fun offersAsk(): Boolean = setups.offersAsk()

    suspend fun ask(conversationId: String): Boolean = setups.ask(conversationId)

    suspend fun isShown(conversationId: String, offer: Boolean): Boolean = setups.isShown(conversationId, offer)

    suspend fun shown(conversationId: String, offer: Boolean) = setups.shown(conversationId, offer)
}
