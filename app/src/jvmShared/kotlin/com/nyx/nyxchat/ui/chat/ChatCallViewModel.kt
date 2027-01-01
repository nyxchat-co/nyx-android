package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.usecase.ObserveConversationCallsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationBlockedUseCase
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.whistle.MailboxDids
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the chat header offers for calls (`docs/protocols/calls.md`, "On the device"). */
sealed interface ChatCallEntry {
    /** A whistle, a group, a pending chat or a mediator without calls: no button at all. */
    data object Hidden : ChatCallEntry

    data object Ready : ChatCallEntry

    /** A mailbox chat, or a device that uses Tor: the call is offered behind a warning that it shows the phone's IP address to the call server. */
    data object Warned : ChatCallEntry
}

/** Whether the call button is live: it places the call, or asks first. */
fun ChatCallEntry.isCallable(): Boolean = this == ChatCallEntry.Ready || this == ChatCallEntry.Warned

/**
 * Whether the calls of the chat whose own DID is [ownDid] ride a mailbox, asked again when the chat starts or stops taking
 * actions: a linked device gets a DID of its own then, under the same [ownDid].
 */
@Composable
internal fun rememberCallMailbox(ownDid: String?, takesActions: Boolean, isMailbox: suspend (String?) -> Boolean): State<Boolean> = produceState(false, ownDid, takesActions) { value = isMailbox(ownDid) }

/**
 * The header's call buttons. Kept out of `ChatViewModel` so the call layer is built only when a
 * chat shows its buttons. A call that leaves Tor, in a mailbox chat or at a level
 * that uses Tor, asks about the IP address first and never changes the level; a call is never offered
 * in a whistle thread.
 */
@HiltViewModel
class ChatCallViewModel @Inject constructor(
    private val controller: dagger.Lazy<CallController>,
    observeTorForAll: ObserveTorForAllUseCase,
    private val setBlocked: SetConversationBlockedUseCase,
    private val observeCalls: ObserveConversationCallsUseCase,
    private val mailboxDids: MailboxDids,
    private val paywall: PaywallGate,
    private val deviceDids: DeviceReceiveDids = DeviceReceiveDids.None,
    private val setups: ChatSetups = ChatSetups { flowOf(null) },
) : ViewModel() {
    private val torForAll: StateFlow<Boolean> = observeTorForAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val listed: StateFlow<Boolean> get() = controller.get().available

    val tor: StateFlow<Boolean> get() = torForAll

    /** Whether the DID this device speaks as for [did], our DID in a chat, is a mailbox: its calls ride the mailbox's own socket and ask first. */
    suspend fun isMailbox(did: String?): Boolean = did != null && unlessLocked(false) { mailboxDids.isMailbox(deviceDids.speakingAs(listOf(did)).firstOrNull() ?: did) }

    fun entry(callable: Boolean, listed: Boolean, tor: Boolean, mailbox: Boolean = false): ChatCallEntry = when {
        !callable -> ChatCallEntry.Hidden
        mailbox -> ChatCallEntry.Warned
        !listed -> ChatCallEntry.Hidden
        tor -> ChatCallEntry.Warned
        else -> ChatCallEntry.Ready
    }

    /** Whether the mediator asks for a subscription this account does not have: the paywall opened and no call goes out. */
    suspend fun paywallBlocks(): Boolean = unlessLocked(false) { paywall.blocks(PaywallReason.CALL) }

    /** Another call is on: a second one cannot be placed. */
    fun isBusy(): Boolean = controller.get().state.value.isEngaged

    fun calls(conversationId: String) = observeCalls(conversationId)

    /** Whether a call is offered in [conversationId] on this device ([ChatSetups.observeNoCall]). */
    fun callsHere(conversationId: String): Flow<Boolean> = setups.observeNoCall().map { conversationId !in it }

    fun block(conversationId: String, blocked: Boolean) {
        viewModelScope.launch {
            if (blocked) {
                val calls = controller.get()
                val state = calls.state.value
                if (state.isEngaged && state.call?.conversationId == conversationId) calls.handle(CallEvent.HangUp)
            }
            setBlocked(conversationId, blocked)
        }
    }

    /** Starts the call; [onStarted] opens the call window once the state machine took it, [onFailed] runs when it did not. */
    fun start(conversationId: String, media: CallMedia, warned: Boolean, onFailed: () -> Unit = {}, onStarted: () -> Unit) {
        viewModelScope.launch { if (unlessLocked(false) { controller.get().start(conversationId, media, warned) }) onStarted() else onFailed() }
    }

    suspend fun needsWarning(conversationId: String): Boolean = unlessLocked(true) { controller.get().needsWarning(conversationId) }
}
