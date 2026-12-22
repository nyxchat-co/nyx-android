package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.ui.contactinfo.ContactInfoSheet
import com.nyx.nyxchat.ui.contactinfo.hasContactInfo
import dev.chrisbanes.haze.HazeState

internal fun Conversation.offersContactInfo(): Boolean = hasContactInfo()

@Composable
internal fun ContactInfoHost(conversationId: String, onDismiss: () -> Unit, hazeState: HazeState?) {
    ContactInfoSheet(conversationId = conversationId, onDismiss = onDismiss, hazeState = hazeState)
}
