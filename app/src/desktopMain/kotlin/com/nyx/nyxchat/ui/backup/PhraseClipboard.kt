package com.nyx.nyxchat.ui.backup

import com.nyx.nyxchat.utils.PlatformContext
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.util.Timer
import kotlin.concurrent.schedule

object PhraseClipboard {
    const val CLEAR_AFTER_MILLIS = 60_000L

    private val timer = Timer("phrase-clipboard", true)
    private var pending: java.util.TimerTask? = null

    @Synchronized
    fun copy(@Suppress("UNUSED_PARAMETER") context: PlatformContext, words: List<String>) {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val phrase = words.joinToString(" ")
        clipboard.setContents(StringSelection(phrase), null)
        pending?.cancel()
        pending = timer.schedule(CLEAR_AFTER_MILLIS) {
            val current = runCatching { clipboard.getData(DataFlavor.stringFlavor) as? String }.getOrNull()
            if (current == null || current == phrase) clipboard.setContents(StringSelection(""), null)
        }
    }
}
