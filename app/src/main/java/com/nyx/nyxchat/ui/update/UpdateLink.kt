package com.nyx.nyxchat.ui.update

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.usecase.GetUpdateChannelUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

private const val TAG = "UpdateLink"

/** Where this install came from, for a screen before the PIN: [UpdateRequiredViewModel] asks Play and is made only past it. */
@HiltViewModel
class UpdateLinkViewModel @Inject constructor(getUpdateChannel: GetUpdateChannelUseCase) : ViewModel() {
    val channel: UpdateChannel = getUpdateChannel()
}

/** The one way to open the update of [channel]; no app that takes the link leaves the screen as it is. */
@Composable
internal fun rememberOpenUpdate(channel: UpdateChannel): () -> Unit {
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0]?.language
    return remember(channel, language) {
        {
            val target = channel.target(language, BuildConfig.APPLICATION_ID, SIDELOAD_UPDATE_LISTING)
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target.uri)).apply { target.packageName?.let(::setPackage) }
                context.startActivity(intent)
            } catch (e: Exception) {
                // No app takes the link; the sheet or the strip stays, and so does the way out
                Logger.w(TAG, "The update link could not be opened (${e.javaClass.simpleName})")
            }
        }
    }
}
