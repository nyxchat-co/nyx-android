package com.nyx.nyxchat.desktop.files

import java.awt.Image
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO

/** What a paste or a drop brought into the composer. The bytes and the paths belong to the user: nothing here logs or copies them. */
sealed interface IncomingMedia {
    /** A file the user owns, read in place when it is sent. */
    class FromFile(val file: File) : IncomingMedia {
        override fun toString() = "FromFile"
    }

    /** A picture that has no file, as PNG bytes in memory; the sender's codec re-encodes it. */
    class FromImage(val png: ByteArray) : IncomingMedia {
        override fun toString() = "FromImage(${png.size} bytes)"
    }
}

/** Turns what a [Transferable] holds, from the clipboard or a drop, into [IncomingMedia]. */
object TransferableMedia {
    /** Its files, or when it has none and no text its picture; an empty list when it holds neither or cannot be read. */
    fun read(transferable: Transferable): List<IncomingMedia> {
        files(transferable)?.let { return it }
        if (transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) return emptyList()
        return image(transferable)?.let { listOf(it) }.orEmpty()
    }

    private fun files(transferable: Transferable): List<IncomingMedia>? {
        if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return null
        val list = try {
            transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>
        } catch (e: UnsupportedFlavorException) {
            null
        } catch (e: IOException) {
            null
        }
        return list?.filterIsInstance<File>()?.filter { it.isFile }?.map { IncomingMedia.FromFile(it) }?.takeIf { it.isNotEmpty() }
    }

    private fun image(transferable: Transferable): IncomingMedia? {
        if (!transferable.isDataFlavorSupported(DataFlavor.imageFlavor)) return null
        val picture = try {
            transferable.getTransferData(DataFlavor.imageFlavor) as? Image
        } catch (e: UnsupportedFlavorException) {
            null
        } catch (e: IOException) {
            null
        } ?: return null
        val width = picture.getWidth(null)
        val height = picture.getHeight(null)
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) return null
        val alpha = (picture as? BufferedImage)?.colorModel?.hasAlpha() == true
        val drawn = BufferedImage(width, height, if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        drawn.createGraphics().apply {
            drawImage(picture, 0, 0, null)
            dispose()
        }
        val png = ByteArrayOutputStream()
        return if (ImageIO.write(drawn, "png", png)) IncomingMedia.FromImage(png.toByteArray()) else null
    }

    /** The most pixels a pasted picture may have: what the codec reads. */
    private const val MAX_PIXELS = 100_000_000L
}
