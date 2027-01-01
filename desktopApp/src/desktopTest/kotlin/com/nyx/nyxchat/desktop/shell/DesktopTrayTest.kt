package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.R
import com.nyx.nyxchat.resources.AndroidResources
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class DesktopTrayTest {
    @Test
    fun `the icon is the logo, and a dot stands in its corner while something is unread`() {
        val tray = DesktopTray()
        val (read, unread) = listOf(false, true).map { tray.image(unread = it) }
        System.getenv("TRAY_SHOTS")?.let { dir -> listOf(read, unread).forEachIndexed { i, image -> ImageIO.write(image, "png", File(dir, "tray$i.png")) } }
        fun BufferedImage.at(x: Float, y: Float) = Color(getRGB((width * x).toInt(), (height * y).toInt()), true)

        // The heart of the large star, and the corner of the dot
        assertTrue(read.at(0.69f, 0.69f).run { alpha > 200 && red > 200 && green > 200 })
        assertTrue(unread.at(0.83f, 0.17f).run { alpha > 200 && red > green })
        assertTrue(read.at(0.97f, 0.35f).green < 100)
    }

    @Test
    fun `the tray menu is written again in a language picked later`() = runBlocking {
        val language = MutableStateFlow(Locale.ENGLISH)
        val shown = mutableListOf<String>()
        val tray = DesktopTray()
        tray.worded(R.string.tray_quit) { shown += it }
        val following = launch(Dispatchers.Unconfined) { tray.follow(language) }

        language.value = Locale.GERMAN
        following.cancel()

        assertEquals(listOf(Locale.ENGLISH, Locale.GERMAN).map { AndroidResources.string(R.string.tray_quit, it) }, shown)
    }
}
