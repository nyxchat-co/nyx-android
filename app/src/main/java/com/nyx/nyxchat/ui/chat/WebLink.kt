package com.nyx.nyxchat.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import com.nyx.nyxchat.utils.PlatformContext

internal fun openWebLink(context: PlatformContext, url: String): Boolean {
    val uri = url.toUri().normalizeScheme()
    if (uri.scheme != "https" && uri.scheme != "http") return false
    val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
