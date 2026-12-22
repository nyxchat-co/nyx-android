package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

/** The picture inside an avatar frame; [onError] hands the frame back to the initials. */
@Composable
fun AvatarPhoto(model: Any?, contentDescription: String?, onError: () -> Unit) {
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        onError = { onError() },
    )
}
