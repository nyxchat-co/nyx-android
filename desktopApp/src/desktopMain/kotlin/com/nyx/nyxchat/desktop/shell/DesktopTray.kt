package com.nyx.nyxchat.desktop.shell

import androidx.compose.ui.graphics.toArgb
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.utils.logging.Logger
import java.awt.AWTException
import java.awt.Color
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * The tray icon: Open, Lock now and Quit, and a dot on the icon while something is unread. Where the desktop has no tray ([install]
 * returns false) the window stays the only surface. As a [NotificationSink] it shows the icon's own message, which Windows and
 * macOS draw as a toast; Linux uses [FreedesktopNotificationSink] instead.
 */
@Singleton
class DesktopTray @Inject constructor() : NotificationSink {
    private var icon: TrayIcon? = null
    private val entries = mutableListOf<Pair<Int, (String) -> Unit>>()

    val isInstalled: Boolean get() = icon != null

    /** The menu's entries have no words until [follow] writes them. */
    fun install(onOpen: () -> Unit, onLock: () -> Unit, onQuit: () -> Unit): Boolean {
        if (!SystemTray.isSupported()) return false
        val menu = PopupMenu().apply {
            add(item(R.string.tray_open, onOpen))
            add(item(R.string.tray_lock_now, onLock))
            addSeparator()
            add(item(R.string.tray_quit, onQuit))
        }
        val created = TrayIcon(image(unread = false), TOOLTIP, menu).apply {
            isImageAutoSize = true
            addActionListener { onOpen() }
        }
        SystemTray.getSystemTray().add(created)
        icon = created
        return true
    }

    /** Writes the menu in the app's language, and again at each change of it. */
    suspend fun follow(languages: Flow<Locale>) = languages.collect { locale ->
        entries.forEach { (words, write) -> write(AndroidResources.string(words, locale)) }
    }

    /** [write] puts the words named [words] on an entry, each time [follow] takes a language. */
    internal fun worded(words: Int, write: (String) -> Unit) {
        entries += words to write
    }

    fun setUnread(unread: Boolean) {
        icon?.image = image(unread)
    }

    fun remove() {
        icon?.let { SystemTray.getSystemTray().remove(it) }
        icon = null
    }

    override fun show(id: Int, text: String) {
        icon?.displayMessage(TOOLTIP, text, TrayIcon.MessageType.NONE)
    }

    /** Windows closes a balloon when its icon is added again; macOS and the Java tray offer no way to withdraw one. */
    override fun cancel(id: Int) {
        val shown = icon ?: return
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val tray = SystemTray.getSystemTray()
        try {
            tray.remove(shown)
            tray.add(shown)
        } catch (e: AWTException) {
            Logger.w(TAG, "The tray icon was not added back: ${e.javaClass.simpleName}")
        }
    }

    private fun item(words: Int, action: () -> Unit) = MenuItem().apply {
        addActionListener { action() }
        worded(words) { label = it }
    }

    private fun image(unread: Boolean): BufferedImage = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB).also { image ->
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(NyxDarkColors.background.toArgb())
        g.fillOval(2, 2, SIZE - 4, SIZE - 4)
        g.color = Color(NyxDarkColors.content.toArgb())
        g.fillOval(SIZE / 2 - 4, SIZE / 2 - 4, 8, 8)
        if (unread) {
            g.color = Color(NyxDarkColors.danger.toArgb())
            g.fillOval(SIZE - 12, 0, 12, 12)
        }
        g.dispose()
    }

    private companion object {
        const val TAG = "DesktopTray"
        const val TOOLTIP = "Nyx"
        const val SIZE = 32
    }
}
