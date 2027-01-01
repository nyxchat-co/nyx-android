package com.nyx.nyxchat.ui.share

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.domain.share.model.SharedContent

/** Nothing is shared into the desktop app from another app: files reach a chat by drop, paste or the pickers. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun SharedContentClaim(conversationId: String, onClaimed: (SharedContent, handBack: () -> Unit) -> Unit) = Unit
