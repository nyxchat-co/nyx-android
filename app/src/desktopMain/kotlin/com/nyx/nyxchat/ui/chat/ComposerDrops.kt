package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import com.nyx.nyxchat.domain.share.model.SharedContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What the window took from a drop or a paste: files by their `file:` URIs, and pictures that have no file. */
class DroppedMedia(val files: List<String>, val images: List<ReceivedImage>)

/** Where the window leaves drops and pastes, for the open chat to take. */
val LocalDroppedMedia = staticCompositionLocalOf<Flow<DroppedMedia>> { emptyFlow() }

private val MEDIA_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "mp4", "mov", "webm", "mkv", "3gp")

/** Hands what is dropped or pasted on the window to the open chat's composer, as the attach sheet's picks are. */
@Composable
internal fun ComposerDrops(onFiles: (SharedContent) -> Unit, onImages: (() -> List<ReceivedImage?>) -> Unit) {
    val dropped = LocalDroppedMedia.current
    val files = rememberUpdatedState(onFiles)
    val images = rememberUpdatedState(onImages)
    LaunchedEffect(dropped) {
        dropped.collect { media ->
            if (media.files.isNotEmpty()) {
                val (pictures, documents) = media.files.partition { it.substringAfterLast('.').lowercase() in MEDIA_EXTENSIONS }
                files.value(SharedContent(media = pictures, documents = documents))
            }
            if (media.images.isNotEmpty()) images.value { media.images }
        }
    }
}
