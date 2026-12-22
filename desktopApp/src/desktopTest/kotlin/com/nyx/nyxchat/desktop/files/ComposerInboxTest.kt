package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NyxNotice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ComposerInboxTest {
    private val inApp = InAppNotifier()
    private val ownExports = createTempDirectory("drag-out").toFile()
    private val inbox = ComposerInbox(inApp, ownExports)

    private fun file(): IncomingMedia = IncomingMedia.FromFile(File.createTempFile("drop", ".txt").also { it.deleteOnExit() })

    @Test
    fun `dropped files reach the composer`() = runTest(UnconfinedTestDispatcher()) {
        val file = File.createTempFile("drop", ".txt").also { it.deleteOnExit() }
        val dropped = object : Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
            override fun getTransferData(flavor: DataFlavor): Any = listOf(file)
        }
        val received = mutableListOf<List<IncomingMedia>>()
        val chat = launch { inbox.incoming().collect { received += it } }

        inbox.offer(TransferableMedia.read(dropped))

        assertEquals(file, assertIs<IncomingMedia.FromFile>(received.single().single()).file)
        chat.cancel()
    }

    @Test
    fun `a file of our own drag dropped back into the window is not taken`() = runTest(UnconfinedTestDispatcher()) {
        val received = mutableListOf<List<IncomingMedia>>()
        val chat = launch { inbox.incoming().collect { received += it } }
        val own = File(ownExports, "drag-1/photo.png").apply { parentFile.mkdirs() }.also { it.writeText("x") }

        inbox.offer(listOf(IncomingMedia.FromFile(own), file()))

        assertEquals(1, received.single().size)
        assertNotEquals(own, assertIs<IncomingMedia.FromFile>(received.single().single()).file)
        chat.cancel()
    }

    @Test
    fun `an empty drop is not passed on`() = runTest(UnconfinedTestDispatcher()) {
        val received = mutableListOf<List<IncomingMedia>>()
        val chat = launch { inbox.incoming().collect { received += it } }

        inbox.offer(emptyList())
        inbox.offer(listOf(file()))

        assertEquals(1, received.size)
        chat.cancel()
    }

    @Test
    fun `a drop with no chat open is discarded with a notice and the next chat does not get it`() = runTest(UnconfinedTestDispatcher()) {
        val notices = mutableListOf<NyxNotice>()
        val watcher = launch { inApp.notices.collect { notices += it } }

        inbox.offer(listOf(file()))

        assertEquals(R.string.desktop_drop_without_chat, notices.single().title.res)
        val received = mutableListOf<List<IncomingMedia>>()
        val chat = launch { inbox.incoming().collect { received += it } }
        assertTrue(received.isEmpty())
        chat.cancel()
        watcher.cancel()
    }

    @Test
    fun `what a chat was handed and had not attached goes when the chat closes`() = runTest(UnconfinedTestDispatcher()) {
        val taken = mutableListOf<List<IncomingMedia>>()
        val first = launch { inbox.incoming().collect { taken += it; awaitCancellation() } }
        inbox.offer(listOf(file()))
        inbox.offer(listOf(file()))
        assertEquals(1, taken.size)

        first.cancel()
        val next = mutableListOf<List<IncomingMedia>>()
        val second = launch { inbox.incoming().collect { next += it } }

        assertTrue(next.isEmpty())
        inbox.offer(listOf(file()))
        assertEquals(1, next.size)
        second.cancel()
    }

    @Test
    fun `after the chat closes a drop is discarded again`() = runTest(UnconfinedTestDispatcher()) {
        val notices = mutableListOf<NyxNotice>()
        val watcher = launch { inApp.notices.collect { notices += it } }
        val chat = launch { inbox.incoming().toList() }
        chat.cancel()

        inbox.offer(listOf(file()))

        assertEquals(1, notices.size)
        watcher.cancel()
    }
}
