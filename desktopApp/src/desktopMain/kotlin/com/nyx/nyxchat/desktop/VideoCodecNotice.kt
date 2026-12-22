package com.nyx.nyxchat.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.data.attachments.media.video.LinuxDistro
import com.nyx.nyxchat.domain.attachment.model.VideoCodecRequests
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import com.nyx.nyxchat.ui.components.InfoModal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.datatransfer.StringSelection
import java.io.File

/**
 * Says what this computer lacks to play or send videos, and how to get it: on Linux the command of the distribution, to copy and run
 * in a terminal, on Windows the Media Feature Pack. Nyx does not bring, fetch or install a codec; "Check again" only looks again.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VideoCodecNotice(recheck: suspend () -> Unit) {
    val pending by VideoCodecRequests.pending.collectAsState()
    val choosing by VideoCodecRequests.choosing.collectAsState()
    val support by VideoSupport.state.collectAsState()
    if (choosing) {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.video_codec_title),
            message = stringResource(R.string.video_codec_no_encoder),
            primaryButtonText = stringResource(R.string.video_codec_send_as_file),
            onPrimaryClick = { VideoCodecRequests.choose(true) },
            tertiaryButtonText = stringResource(R.string.button_cancel),
            onTertiaryClick = { VideoCodecRequests.choose(false) },
            onDismiss = { VideoCodecRequests.choose(false) },
        )
        return
    }
    if (!pending) return
    val windows = System.getProperty("os.name").startsWith("Windows")
    val command = remember { if (windows) null else installCommand() }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val body = when {
        windows -> stringResource(R.string.video_codec_windows)
        support.gap == VideoSupport.Gap.NO_ENCODER -> stringResource(R.string.video_codec_no_encoder)
        else -> stringResource(R.string.video_codec_missing)
    }
    val how = when {
        windows -> null
        command != null -> stringResource(R.string.video_codec_install) + "\n\n" + command
        else -> stringResource(R.string.video_codec_install_generic)
    }
    InfoModal(
        isVisible = true,
        title = stringResource(R.string.video_codec_title),
        message = listOfNotNull(body, how).joinToString("\n\n"),
        primaryButtonText = stringResource(R.string.video_codec_check_again),
        onPrimaryClick = {
            scope.launch {
                withContext(Dispatchers.IO) { recheck() }
                if (VideoSupport.state.value.canPlay && VideoSupport.state.value.canSend) VideoCodecRequests.taken()
            }
        },
        secondaryButtonText = command?.let { stringResource(R.string.video_codec_copy) },
        onSecondaryClick = command?.let { text -> { scope.launch { clipboard.setClipEntry(ClipEntry(StringSelection(text))) } } },
        tertiaryButtonText = stringResource(R.string.verify_link_ok),
        onTertiaryClick = { VideoCodecRequests.taken() },
        onDismiss = { VideoCodecRequests.taken() },
    )
}

/** The command for this Linux, from `/etc/os-release` or `/usr/lib/os-release`; null on an image-based system and on one this does not know. */
private fun installCommand(): String? {
    if (File("/run/ostree-booted").exists()) return null
    val release = listOf("/etc/os-release", "/usr/lib/os-release").map(::File).firstOrNull { it.isFile } ?: return null
    return LinuxDistro.installCommand(release.readText())
}
