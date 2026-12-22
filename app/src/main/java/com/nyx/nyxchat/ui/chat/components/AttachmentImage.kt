package com.nyx.nyxchat.ui.chat.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

/** One decrypted picture, an attachment's or a link preview's, loaded through Coil's fetchers; [onError] gets the failure's message. */
@Composable
internal fun AttachmentImage(
    model: Any,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
    onSuccess: () -> Unit = {},
    onError: (message: String?) -> Unit = {},
) {
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        onSuccess = { onSuccess() },
        onError = { state -> onError(state.result.throwable.message) },
    )
}
