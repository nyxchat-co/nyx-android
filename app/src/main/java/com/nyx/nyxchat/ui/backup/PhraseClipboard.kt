package com.nyx.nyxchat.ui.backup

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.nyx.nyxchat.ui.components.SensitiveClip

/**
 * Puts the recovery phrase on the clipboard and takes it off again after [CLEAR_AFTER_MILLIS].
 *
 * The timer lives on the main looper and the application context, so it outlives the screen but not
 * the process, and it waits while the process is frozen: best effort. A clip the user copied since
 * is left alone. Where the clip cannot be read (the app is in the background on API 29+) it is
 * cleared without knowing whose it is.
 */
object PhraseClipboard {
    const val CLEAR_AFTER_MILLIS = 60_000L

    private val handler = Handler(Looper.getMainLooper())

    fun copy(context: Context, words: List<String>) {
        val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
        val phrase = words.joinToString(" ")
        clipboard.setPrimaryClip(SensitiveClip.plainText(phrase))
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ clearIfStillThePhrase(clipboard, phrase) }, CLEAR_AFTER_MILLIS)
    }

    private fun clearIfStillThePhrase(clipboard: ClipboardManager, phrase: String) {
        val clip = clipboard.primaryClip
        if (clip != null && clip.itemCount > 0 && clip.getItemAt(0).text?.toString() != phrase) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(SensitiveClip.plainText(""))
        }
    }
}
