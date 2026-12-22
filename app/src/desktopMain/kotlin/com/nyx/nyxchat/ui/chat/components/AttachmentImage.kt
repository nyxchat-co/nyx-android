package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** Decodes the picture a model names, as the window's data layer does; the root provides it. */
val LocalPictures = staticCompositionLocalOf<suspend (Any) -> ImageBitmap> { error("No pictures: the window must provide the ones of the Dagger component") }

private sealed interface Loaded {
    data object Pending : Loaded

    class Done(val bitmap: ImageBitmap) : Loaded

    class Failed(val message: String?) : Loaded
}

/** One decrypted picture, an attachment's or a link preview's; [onError] gets the reason's name. */
@Composable
internal fun AttachmentImage(
    model: Any,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
    onSuccess: () -> Unit = {},
    onError: (message: String?) -> Unit = {},
) {
    val pictures = LocalPictures.current
    val loaded by produceState<Loaded>(Loaded.Pending, model, pictures) {
        value = try {
            Loaded.Done(pictures(model))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Loaded.Failed(e.message)
        }
    }
    when (val state = loaded) {
        Loaded.Pending -> Unit
        is Loaded.Done -> {
            Image(bitmap = state.bitmap, contentDescription = contentDescription, modifier = modifier, contentScale = contentScale)
            LaunchedEffect(state) { onSuccess() }
        }
        is Loaded.Failed -> LaunchedEffect(state) { onError(state.message) }
    }
}
