package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What a desktop shortcut asks of the chat list's search. */
enum class ChatListSearch { QUICK_SWITCH, MESSAGES }

/** A row of the chat list as a shortcut reaches it: [open] is what a tap on the row does. */
class OpenableChat(val id: String, val open: () -> Unit)

/** Where the chat list leaves the rows it shows, in order, for shortcuts that jump to a chat. */
fun interface VisibleChats {
    fun show(chats: List<OpenableChat>)
}

/** Requests for the chat list's search. They wait for the list to be on screen. The phone sends none. */
val LocalChatListSearches = staticCompositionLocalOf<Flow<ChatListSearch>> { emptyFlow() }

/** Requests for the search inside the open chat. They go to a chat that is showing, and to none otherwise. */
val LocalChatSearches = staticCompositionLocalOf<Flow<Unit>> { emptyFlow() }

val LocalVisibleChats = staticCompositionLocalOf<VisibleChats?> { null }
