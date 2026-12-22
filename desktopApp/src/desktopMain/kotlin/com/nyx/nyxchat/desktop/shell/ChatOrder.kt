package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.ui.platform.OpenableChat
import com.nyx.nyxchat.ui.platform.VisibleChats
import javax.inject.Inject
import javax.inject.Singleton

/** The chats the list shows, in order, kept for the shortcuts that jump to one; the list leaves them here whenever they change. */
@Singleton
class ChatOrder @Inject constructor() : VisibleChats {
    private var chats = emptyList<OpenableChat>()

    override fun show(chats: List<OpenableChat>) {
        this.chats = chats
    }

    /** Opens the chat at [position], counted from 1. */
    fun jump(position: Int) {
        chats.getOrNull(position - 1)?.open()
    }

    /**
     * Opens the chat [offset] places from [open], the one on screen. With none open, Down opens the first and Up the last. The
     * ends of the list stay where they are.
     */
    fun step(open: String?, offset: Int) {
        val from = chats.indexOfFirst { it.id == open }
        val target = if (from >= 0) from + offset else if (offset > 0) 0 else chats.lastIndex
        chats.getOrNull(target)?.open()
    }
}
