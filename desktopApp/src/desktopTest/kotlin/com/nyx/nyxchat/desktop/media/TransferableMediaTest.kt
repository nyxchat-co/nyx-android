package com.nyx.nyxchat.desktop.media

import com.nyx.nyxchat.desktop.files.IncomingMedia
import com.nyx.nyxchat.desktop.files.TransferableMedia
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TransferableMediaTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `a dropped file list gives its files and leaves directories out`() {
        val file = folder.newFile("a.txt")
        val directory = folder.newFolder("d")

        val media = TransferableMedia.read(Offer(DataFlavor.javaFileListFlavor, listOf(file, directory)))

        assertEquals(listOf(file), media.map { assertIs<IncomingMedia.FromFile>(it).file })
    }

    @Test
    fun `a pasted picture becomes PNG bytes`() {
        val media = TransferableMedia.read(Offer(DataFlavor.imageFlavor, BufferedImage(8, 6, BufferedImage.TYPE_INT_RGB)))

        val png = assertIs<IncomingMedia.FromImage>(media.single()).png
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
    }

    @Test
    fun `text alone gives nothing`() {
        assertTrue(TransferableMedia.read(StringSelection("hello")).isEmpty())
    }

    private class Offer(private val flavor: DataFlavor, private val data: Any) : Transferable {
        override fun getTransferDataFlavors() = arrayOf(flavor)

        override fun isDataFlavorSupported(requested: DataFlavor) = requested == flavor

        override fun getTransferData(requested: DataFlavor): Any = data
    }
}
