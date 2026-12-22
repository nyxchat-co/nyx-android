package com.nyx.nyxchat.ui.attachmentviewer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class ViewerChatAction { REPLY, SHOW }

/** What the viewer asks the chat below it to do with [messageId] once the viewer has closed. */
data class ViewerChatRequest(val conversationId: String, val messageId: String, val action: ViewerChatAction)

/** The one request on its way from the viewer to its chat; the chat takes it when it is back on screen. */
@Singleton
class ViewerChatRequests @Inject constructor() {
    private val _pending = MutableStateFlow<ViewerChatRequest?>(null)
    val pending: StateFlow<ViewerChatRequest?> = _pending.asStateFlow()

    fun post(request: ViewerChatRequest) {
        _pending.value = request
    }

    fun take(request: ViewerChatRequest) {
        _pending.update { if (it == request) null else it }
    }

    /**
     * The chat's one attempt at [request]: it scrolls to the message, and a reply starts once the
     * message is in the window ([messageHeld]) and the composer can take one ([canReply]). The
     * request is taken whatever happens, also when the chat leaves the screen meanwhile, so it
     * never fires in a later visit.
     */
    suspend fun serve(
        request: ViewerChatRequest,
        jumpTo: (String) -> Unit,
        messageHeld: suspend (String) -> Boolean,
        canReply: () -> Boolean,
        startReply: (String) -> Unit,
    ) {
        try {
            jumpTo(request.messageId)
            if (request.action == ViewerChatAction.REPLY && messageHeld(request.messageId) && canReply()) startReply(request.messageId)
        } finally {
            take(request)
        }
    }
}
