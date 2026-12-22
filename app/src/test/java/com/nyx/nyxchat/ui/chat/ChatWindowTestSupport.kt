package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageWindow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** A window that holds all of [messages], with nothing older: what a short conversation reads as. */
internal fun windowFlowOf(messages: List<Message>): Flow<MessageWindow> = flowOf(MessageWindow(messages, hasOlder = false))
