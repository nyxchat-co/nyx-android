package com.nyx.nyxchat.ui.platform

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/** Opens the system picker for one image; the result is its URI, or null when the user backed out. */
@Composable
fun rememberImagePicker(onPicked: (String?) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> onPicked(uri?.toString()) }
    return remember(launcher) { { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }
}

/** Opens the system photo picker for at most [maxItems] items, with videos when the caller passes true. */
@Composable
fun rememberPhotoPicker(maxItems: Int, onPicked: (List<String>) -> Unit): (withVideo: Boolean) -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxItems)) { uris -> onPicked(uris.map { it.toString() }) }
    return remember(launcher) {
        { withVideo ->
            val media = if (withVideo) ActivityResultContracts.PickVisualMedia.ImageAndVideo else ActivityResultContracts.PickVisualMedia.ImageOnly
            launcher.launch(PickVisualMediaRequest(media))
        }
    }
}

/** Opens the system document picker for any files; its grants are persistable. */
@Composable
fun rememberDocumentPicker(onPicked: (List<String>) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> onPicked(uris.map { it.toString() }) }
    return remember(launcher) { { launcher.launch(arrayOf("*/*")) } }
}
