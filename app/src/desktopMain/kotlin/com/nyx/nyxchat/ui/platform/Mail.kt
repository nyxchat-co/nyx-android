package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import java.awt.Desktop
import java.net.URI

/** Opens a `mailto:` link in the desktop's mail app; false when there is none. */
@Composable
fun rememberMailOpener(): (String) -> Boolean = { link ->
    runCatching {
        val desktop = Desktop.getDesktop()
        (Desktop.isDesktopSupported() && desktop.isSupported(Desktop.Action.MAIL)).also { if (it) desktop.mail(URI(link)) }
    }.getOrDefault(false)
}
