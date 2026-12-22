package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif")
private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "webm", "mkv", "3gp")

@Composable
fun rememberImagePicker(onPicked: (String?) -> Unit): () -> Unit = rememberFileChooser(multiple = false, extensions = IMAGE_EXTENSIONS) { onPicked(it.firstOrNull()) }

@Composable
fun rememberPhotoPicker(maxItems: Int, onPicked: (List<String>) -> Unit): (withVideo: Boolean) -> Unit {
    val choose = rememberFileChooser(multiple = true, extensions = IMAGE_EXTENSIONS + VIDEO_EXTENSIONS) { onPicked(it.take(maxItems)) }
    return { choose() }
}

@Composable
fun rememberDocumentPicker(onPicked: (List<String>) -> Unit): () -> Unit = rememberFileChooser(multiple = true, extensions = null, onPicked = onPicked)

@Composable
private fun rememberFileChooser(multiple: Boolean, extensions: Set<String>?, onPicked: (List<String>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val latest = rememberUpdatedState(onPicked)
    return {
        scope.launch {
            val chosen = withContext(Dispatchers.IO) {
                val dialog = FileDialog(null as Frame?, "", FileDialog.LOAD).apply {
                    isMultipleMode = multiple
                    if (extensions != null) setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in extensions }
                    isVisible = true
                }
                dialog.files.map { it.toURI().toString() }
            }
            latest.value(chosen)
        }
    }
}
