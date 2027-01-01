package com.nyx.nyxchat.desktop.shell

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.res.loadXmlImageVector
import androidx.compose.ui.unit.Density
import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.ui.theme.NyxDarkColors
import com.nyx.nyxchat.utils.logging.Logger
import java.awt.AWTException
import java.awt.AlphaComposite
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
import org.xml.sax.InputSource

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
        // Read once, when the first icon is made
        if (MAC) System.setProperty("apple.awt.enableTemplateImages", "true")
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

    /** Our logo, with a dot while something is [unread]. macOS takes its shape only and paints it like the icons beside it, so there it has no tile. */
    internal fun image(unread: Boolean): BufferedImage = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB).also { image ->
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        if (!MAC) {
            g.color = Color(NyxDarkColors.background.toArgb())
            g.fillRoundRect(0, 0, SIZE, SIZE, SIZE / 3, SIZE / 3)
        }
        val inset = if (MAC) SIZE / 16 else SIZE / 8
        g.drawImage(logo, inset, inset, SIZE - 2 * inset, SIZE - 2 * inset, null)
        if (unread) {
            // The gap keeps the dot apart from the logo where both have one colour
            g.composite = AlphaComposite.Clear
            g.fillOval(SIZE - DOT - GAP, -GAP, DOT + 2 * GAP, DOT + 2 * GAP)
            g.composite = AlphaComposite.SrcOver
            g.color = Color(NyxDarkColors.danger.toArgb())
            g.fillOval(SIZE - DOT, 0, DOT, DOT)
        }
        g.dispose()
    }

    private val logo: BufferedImage by lazy {
        val vector = AndroidResources.open("drawable", R.drawable.logo).use { loadXmlImageVector(InputSource(it), Density(1f)) }
        val bitmap = ImageBitmap(SIZE, SIZE)
        val canvas = Canvas(bitmap)
        canvas.scale(SIZE / vector.viewportWidth, SIZE / vector.viewportHeight)
        val fill = Paint().apply { color = NyxDarkColors.content }
        // The rays are too thin for the size of a menu bar
        val outline = Paint().apply {
            color = NyxDarkColors.content
            style = PaintingStyle.Stroke
            strokeWidth = 2.5f
            strokeJoin = StrokeJoin.Round
        }
        for (shape in vector.root.filterIsInstance<VectorPath>()) {
            val path = PathParser().addPathNodes(shape.pathData).toPath()
            canvas.drawPath(path, fill)
            canvas.drawPath(path, outline)
        }
        bitmap.toAwtImage()
    }

    private companion object {
        const val TAG = "DesktopTray"
        const val TOOLTIP = "Nyx"
        const val SIZE = 64
        const val DOT = 22
        const val GAP = 7
        val MAC = System.getProperty("os.name").startsWith("Mac")
    }
}
