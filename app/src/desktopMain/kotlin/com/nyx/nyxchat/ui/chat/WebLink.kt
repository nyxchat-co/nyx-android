package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.utils.PlatformContext
import java.awt.Desktop
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException

internal fun openWebLink(@Suppress("UNUSED_PARAMETER") context: PlatformContext, url: String): Boolean {
    val uri = try {
        URI(url).normalize()
    } catch (e: URISyntaxException) {
        return false
    }
    if (uri.scheme?.lowercase() !in setOf("https", "http")) return false
    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) return false
    return try {
        Desktop.getDesktop().browse(uri)
        true
    } catch (e: IOException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
