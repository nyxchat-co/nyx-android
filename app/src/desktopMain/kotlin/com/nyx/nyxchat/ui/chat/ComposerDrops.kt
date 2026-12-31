package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.domain.share.model.SharedContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** What the window took from a drop or a paste: files by their `file:` URIs, and pictures that have no file. */
class DroppedMedia(val files: List<String>, val images: List<ReceivedImage>)

/** Where the window leaves drops and pastes, for the open chat to take. */
val LocalDroppedMedia = staticCompositionLocalOf<Flow<DroppedMedia>> { emptyFlow() }

/** Whether files or a picture are being dragged over the window right now. */
val LocalDragOver = staticCompositionLocalOf<StateFlow<Boolean>> { MutableStateFlow(false) }

/** The window's paste of files and pictures, for a layer of its own, which the window's key handler does not reach. */
val LocalMediaPaste = staticCompositionLocalOf<Modifier> { Modifier }

private val MEDIA_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "mp4", "mov", "webm", "mkv", "3gp")

/** [files] split by kind: pictures and videos are prepared as photos, and only the rest goes as documents. */
internal fun sharedContentOf(files: List<String>): SharedContent {
    val (media, documents) = files.partition { it.substringAfterLast('.').lowercase() in MEDIA_EXTENSIONS }
    return SharedContent(media = media, documents = documents)
}

/** Hands what is dropped or pasted on the window to the open chat's composer, as the attach sheet's picks are. */
@Composable
internal fun ComposerDrops(onFiles: (SharedContent) -> Unit, onImages: (() -> List<ReceivedImage?>) -> Unit) {
    val dropped = LocalDroppedMedia.current
    val files = rememberUpdatedState(onFiles)
    val images = rememberUpdatedState(onImages)
    LaunchedEffect(dropped) {
        dropped.collect { media ->
            if (media.files.isNotEmpty()) files.value(sharedContentOf(media.files))
            if (media.images.isNotEmpty()) images.value { media.images }
        }
    }
}
