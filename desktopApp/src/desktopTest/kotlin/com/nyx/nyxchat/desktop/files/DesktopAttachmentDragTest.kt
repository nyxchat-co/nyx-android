package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.repository.AttachmentExportRepository
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DesktopAttachmentDragTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dirs by lazy {
        val cache = folder.newFolder("cache")
        object : AppDirs {
            override val files = cache
            override val noBackupFiles = cache
            override val cache = cache
            override fun database(name: String) = File(cache, name)
        }
    }

    private class FakeExport(val gate: CountDownLatch? = null) : AttachmentExportRepository {
        val savedOn = mutableListOf<String>()

        override suspend fun options(attachmentId: String) = ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SaveDocument("note.txt", "text/plain"))

        override suspend fun save(attachmentId: String, documentUri: String): ExportAttachmentResult {
            savedOn += Thread.currentThread().name
            gate?.await(10, TimeUnit.SECONDS)
            File(documentUri).writeText(attachmentId)
            return ExportAttachmentResult.Saved
        }

        override suspend fun handOver(attachmentId: String, action: ExportAction): ExportAttachmentResult = error("not used")

        override suspend fun finished(handover: ExportHandover) = Unit
    }

    private fun DesktopAttachmentDrag.dropOf(id: String): File {
        val files = begin(id).transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>
        return files.single() as File
    }

    @Test
    fun `the file is written on a thread of its own and the drop gets it`() {
        val export = FakeExport()
        val drag = DesktopAttachmentDrag(export, dirs)

        val file = drag.dropOf("a")

        assertEquals("a", file.readText())
        assertEquals("note.txt", file.name)
        assertTrue(export.savedOn.single().startsWith("attachment-drag"), export.savedOn.single())
    }

    @Test
    fun `a drag of ours is known while it lasts, so the window does not offer to take it`() {
        val drag = DesktopAttachmentDrag(FakeExport(), dirs)
        val started = drag.begin("a")
        assertTrue(drag.dragging)

        started.finish()

        assertFalse(drag.dragging)
    }

    @Test
    fun `the file is still there when the drag ends and goes with the next drag`() {
        val drag = DesktopAttachmentDrag(FakeExport(), dirs)
        val first = drag.begin("a")
        val file = first.transferable.getTransferData(DataFlavor.javaFileListFlavor).let { (it as List<*>).single() as File }

        first.finish()

        assertTrue(file.isFile)
        val second = drag.dropOf("b")
        assertFalse(file.exists())
        assertNotEquals(file, second)
    }

    @Test
    fun `a drag that ends before the file is written gives nothing`() {
        val gate = CountDownLatch(1)
        val drag = DesktopAttachmentDrag(FakeExport(gate), dirs)
        val started = drag.begin("a")

        started.finish()
        gate.countDown()

        assertFailsWith<IOException> { started.transferable.getTransferData(DataFlavor.javaFileListFlavor) }
    }

    @Test
    fun `files left by an earlier run go when the app starts`() {
        val left = File(DesktopAttachmentDrag.folder(dirs), "drag-old/x.txt").apply { parentFile.mkdirs() }.also { it.writeText("x") }

        DesktopAttachmentDrag(FakeExport(), dirs)

        assertFalse(left.exists())
    }
}
