package com.nyx.nyxchat.ui.chat

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.nyx.nyxchat.domain.attachment.FeaturesLimits
import com.nyx.nyxchat.utils.rememberPlatformContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Takes an image pasted into the composer or inserted by its keyboard and hands it on as a read to run while the sender's grant lives. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberImageReceiver(onImagesReceived: ((() -> List<ReceivedImage?>) -> Unit)?): ReceiveContentListener {
    val latest by rememberUpdatedState(onImagesReceived)
    val resolver = rememberPlatformContext().contentResolver
    return remember {
        ReceiveContentListener { content ->
            if (!content.hasMediaType(MediaType.Image)) return@ReceiveContentListener content
            val uris = mutableListOf<Uri>()
            val rest = content.consume { item ->
                item.uri?.let(uris::add) != null
            }
            if (uris.isNotEmpty()) latest?.invoke { uris.map(resolver::readReceivedImage) }
            rest
        }
    }
}

/**
 * Reads [uri] whole, up to the largest size an attachment can have; null when it cannot be read or
 * is over that size. A keyboard's grant ends when the receiving listener returns, so this runs in it.
 */
private fun ContentResolver.readReceivedImage(uri: Uri): ReceivedImage? = try {
    openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(CHUNK)
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            out.write(chunk, 0, read)
            if (out.size() > FeaturesLimits.MAX_PADDED_SIZE) return@use null
        }
        ReceivedImage(out.toByteArray(), getType(uri))
    }
} catch (e: IOException) {
    null
} catch (e: SecurityException) {
    null
}

private const val CHUNK = 16 * 1024
