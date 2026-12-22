package com.nyx.nyxchat.ui.components

import android.content.ClipData
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard

/**
 * Builds the [ClipData] of text the app copies, marked sensitive, so the system keeps it out of the
 * clipboard preview and overlay it shows after a copy (API 33+) and a keyboard's clipboard strip
 * leaves it out. What a user copies from a chat, a link in a message say, can name a person or a
 * place, and the preview would put it on a screen another person may be looking at.
 *
 * The mark is a boolean in the clip's extras under one key. API 33 names it
 * `ClipDescription.EXTRA_IS_SENSITIVE`; earlier releases do not define the constant, but keyboards
 * and clipboard managers read the same string there, so it is set on every API level.
 */
object SensitiveClip {

    /** `ClipDescription.EXTRA_IS_SENSITIVE` as a string: the one key, whichever API level reads it. */
    const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /** A plain-text clip of [text], marked sensitive. */
    fun plainText(text: String): ClipData {
        val clip = ClipData.newPlainText(null, text)
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        return clip
    }
}

/**
 * A [Clipboard] that marks every text written to it sensitive and otherwise hands over to
 * [platform]: the selection of Compose text copies through `LocalClipboard`, not through
 * [SensitiveClip].
 */
/** [text] as a clipboard entry the system keeps out of previews. */
fun sensitiveClipEntry(text: String): ClipEntry = ClipEntry(SensitiveClip.plainText(text))

internal class SensitiveClipboard(private val platform: Clipboard) : Clipboard by platform {
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val text = clipEntry?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
        platform.setClipEntry(if (text == null) clipEntry else ClipEntry(SensitiveClip.plainText(text.toString())))
    }
}

/** Runs [content] with a clipboard that marks what it copies sensitive, so selecting text in it does not show the copy in the clipboard preview. */
@Composable
fun SensitiveClipboardProvider(content: @Composable () -> Unit) {
    val platform = LocalClipboard.current
    val sensitive = remember(platform) { SensitiveClipboard(platform) }
    CompositionLocalProvider(LocalClipboard provides sensitive, content = content)
}
