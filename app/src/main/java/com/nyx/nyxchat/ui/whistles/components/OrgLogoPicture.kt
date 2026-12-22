package com.nyx.nyxchat.ui.whistles.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.nyx.nyxchat.domain.model.OrgLogoRef

/**
 * Loads the logo as an [OrgLogoRef], which only `OrgLogoFetcher` opens. Memory cache only: a disk cache would leave a
 * plaintext record on the device of which organisation logos this user loaded.
 */
@Composable
fun OrgLogoPicture(url: String, contentDescription: String?, onSuccess: () -> Unit, onError: () -> Unit) {
    val context = LocalContext.current
    val request = remember(context, url) {
        ImageRequest.Builder(context)
            .data(OrgLogoRef(url))
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = Modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        onSuccess = { onSuccess() },
        onError = { onError() },
    )
}
