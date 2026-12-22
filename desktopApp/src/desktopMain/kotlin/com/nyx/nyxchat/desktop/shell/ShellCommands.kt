package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.ui.platform.ChatListSearch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the window's surroundings ask of the shell. A notification carries no conversation, so a click on it brings the window
 * forward on the chat list. A ringing call brings the window forward as it is. A shortcut or a menu item runs a
 * [ShortcutCommand], which only the open window takes: with the window on its way in, nothing is waiting for it.
 */
@Singleton
class ShellCommands @Inject constructor() {
    private val list = Channel<Unit>(Channel.CONFLATED)

    val showList: Flow<Unit> = list.receiveAsFlow()

    fun requestList() {
        list.trySend(Unit)
    }

    private val raise = Channel<Unit>(Channel.CONFLATED)

    val raises: Flow<Unit> = raise.receiveAsFlow()

    fun requestRaise() {
        raise.trySend(Unit)
    }

    private val commands = MutableSharedFlow<ShortcutCommand>(extraBufferCapacity = COMMAND_BUFFER)

    val shortcuts: Flow<ShortcutCommand> = commands

    fun run(command: ShortcutCommand) {
        commands.tryEmit(command)
    }

    private val searches = Channel<ChatListSearch>(Channel.CONFLATED)

    /** Searches the chat list is to open; they wait for the list to be on screen. */
    val chatListSearches: Flow<ChatListSearch> = searches.receiveAsFlow()

    fun requestChatListSearch(search: ChatListSearch) {
        searches.trySend(search)
    }

    /** Searches the open chat is to start; they go to a chat that is showing and to none otherwise. */
    val chatSearches = MutableSharedFlow<Unit>(extraBufferCapacity = COMMAND_BUFFER)

    private companion object {
        const val COMMAND_BUFFER = 8
    }
}
