package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.domain.share.model.SharedContent

/** Android takes files from the attach sheet, the keyboard and the share sheet; nothing is dropped on the window. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun ComposerDrops(onFiles: (SharedContent) -> Unit, onImages: (() -> List<ReceivedImage?>) -> Unit) = Unit
