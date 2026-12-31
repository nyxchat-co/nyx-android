package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import com.nyx.nyxchat.ui.chat.components.AttachmentDrag
import com.nyx.nyxchat.ui.chat.components.AttachmentDragSource
import kotlinx.coroutines.runBlocking
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gives an attachment to the system when it is dragged out of the window. The file is written on a thread of its own as the drag
 * starts, into a folder under the app's cache, and the drop waits for it. It stays when the drag ends, since the file manager
 * may still be copying it; the next drag deletes what is left, and so does the end of the app.
 */
@Singleton
class DesktopAttachmentDrag @Inject constructor(
    private val export: AttachmentExportRepository,
    dirs: AppDirs,
) : AttachmentDragSource {
    private val root = folder(dirs).apply {
        deleteRecursively()
        mkdirs()
        Runtime.getRuntime().addShutdownHook(Thread { deleteRecursively() })
    }
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "attachment-drag").apply { isDaemon = true } }

    /** A drag of ours is under way: held over the window, it is not something to send. */
    @Volatile
    var dragging = false
        private set

    override fun begin(attachmentId: String): AttachmentDrag {
        dragging = true
        val written = worker.submit<File> {
            root.listFiles()?.forEach { it.deleteRecursively() }
            write(attachmentId)
        }
        return AttachmentDrag(Drop(written)) {
            dragging = false
            written.cancel(true)
        }
    }

    private fun write(attachmentId: String): File {
        val name = runBlocking { export.options(attachmentId) }.save?.fileName ?: throw IOException("Not offered")
        val directory = Files.createTempDirectory(root.toPath(), "drag-").toFile()
        val target = File(directory, File(name).name)
        if (runBlocking { export.save(attachmentId, target.path) } !is ExportAttachmentResult.Saved) {
            directory.deleteRecursively()
            throw IOException("Not exported")
        }
        return target
    }

    private class Drop(private val written: Future<File>) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.javaFileListFlavor)

        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor

        override fun getTransferData(flavor: DataFlavor): Any {
            if (!isDataFlavorSupported(flavor)) throw UnsupportedFlavorException(flavor)
            try {
                return listOf(written.get(DROP_WAIT_SECONDS, TimeUnit.SECONDS))
            } catch (e: ExecutionException) {
                throw IOException("The file could not be written", e.cause)
            } catch (e: CancellationException) {
                throw IOException("The drag has ended", e)
            } catch (e: TimeoutException) {
                throw IOException("The file took too long to write", e)
            }
        }
    }

    companion object {
        private const val FOLDER = "drag-out"
        private const val DROP_WAIT_SECONDS = 60L

        /** Where the files of drags are written; what is dropped back into the window from here is not ours to send. */
        fun folder(dirs: AppDirs) = File(dirs.cache, FOLDER)
    }
}
