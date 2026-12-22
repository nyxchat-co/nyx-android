package com.nyx.nyxchat.ui.chat

import androidx.activity.result.contract.ActivityResultContract
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * The export of a received item from the chat or the viewer (`docs/protocols/attachments.md`, "On the device"): the menu
 * lists what the item offers, an "Open with" or a "Share" of a file asks first and hands the item
 * over only after Continue, the copy goes when the other app returns, a save starts the picker with
 * the name and the type the options give and goes into the document the user created, and each
 * refusal or failure says its short line, a locked session none. A
 * copy or a save shows as preparing while it runs, and nothing starts in another app once the user
 * has left the screen: a copy ready by then is deleted at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentExportControllerTest {

    private val exportAttachment: ExportAttachmentUseCase = mock()
    private val contract: ActivityResultContract<ExportHandover, Unit> = mock()
    private val messages = mutableListOf<Int>()

    // The menu

    @Test
    fun `should list what the item offers, the two hand-offs first and the save last`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE, ExportAction.SHARE, ExportAction.OPEN_WITH), ExportWarning.OTHER_APP, SAVED))

        export.open(FILE_ITEM)
        advanceUntilIdle()

        val menu = export.state.value.menu
        assertEquals(listOf(ExportAction.OPEN_WITH, ExportAction.SHARE, ExportAction.SAVE), menu?.actions)
        assertEquals(ExportWarning.OTHER_APP, menu?.warning)
        assertSame(FILE_ITEM, menu?.item)
        verify(exportAttachment).invoke(ExportAttachmentRequest.Options(ITEM))
    }

    @Test
    fun `should raise no menu for an item that offers nothing, as one in a whistle or one not here`() = runTest {
        val export = controller()
        offers(ExportOptions.NONE)

        export.open(FILE_ITEM)
        advanceUntilIdle()

        assertEquals(AttachmentExportUi(), export.state.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `should raise no menu for a chosen action the item does not offer`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SAVED))

        export.open(PHOTO_ITEM, ExportAction.OPEN_WITH)
        advanceUntilIdle()

        assertEquals(AttachmentExportUi(), export.state.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `should not even ask for an item whose tile offers no export`() = runTest {
        val export = controller()

        export.open(FILE_ITEM.copy(actions = emptySet()))
        advanceUntilIdle()

        verifyNoInteractions(exportAttachment)
        assertNull(export.state.value.menu)
    }

    @Test
    fun `should drop the menu when it is dismissed, and an action it did not list`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SAVED))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        export.choose(ExportAction.SHARE)
        assertTrue("an action not listed changes nothing", export.state.value.menu != null)

        export.dismissMenu()
        assertEquals(AttachmentExportUi(), export.state.value)
        verify(exportAttachment, never()).invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))
    }

    // Open with and Share

    @Test
    fun `should ask before a file goes to another app, then hand it off on Continue and delete the copy on return`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.OPEN_WITH, ExportAction.SHARE, ExportAction.SAVE), ExportWarning.OFFICE_DOCUMENT, SAVED))
        val handover = handover(ExportAction.OPEN_WITH)
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.OPEN_WITH))).thenReturn(ExportAttachmentResult.HandedOver(handover))
        export.open(FILE_ITEM)
        advanceUntilIdle()

        // When - Open with: the confirmation first, and nothing copied yet
        export.choose(ExportAction.OPEN_WITH)
        advanceUntilIdle()
        assertEquals(ExportConfirmationUi(ITEM, ExportAction.OPEN_WITH, ExportWarning.OFFICE_DOCUMENT), export.state.value.confirmation)
        assertNull(export.state.value.menu)
        verify(exportAttachment, never()).invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.OPEN_WITH))

        // When - Continue: the copy is made and the screen is to start it
        export.confirm()
        advanceUntilIdle()
        assertNull(export.state.value.confirmation)
        assertEquals(ExportLaunch.Handover(handover), export.state.value.launch)

        // When - the screen started it, and the other app returned
        export.onLaunched()
        assertNull(export.state.value.launch)
        assertEquals(ExportLaunch.Handover(handover), export.state.value.awaiting)
        export.onHandoverReturned()
        advanceUntilIdle()

        // Then - the copy goes, and the state is clear
        verify(exportAttachment).invoke(ExportAttachmentRequest.Finished(handover))
        assertEquals(AttachmentExportUi(), export.state.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `should send nothing when the confirmation is cancelled`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.OTHER_APP))
        export.open(FILE_ITEM)
        advanceUntilIdle()

        export.choose(ExportAction.SHARE)
        export.dismissConfirmation()
        advanceUntilIdle()

        assertEquals(AttachmentExportUi(), export.state.value)
        verify(exportAttachment, never()).invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))
    }

    @Test
    fun `should hand off media that needs no confirmation at once`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SAVED))
        val handover = handover(ExportAction.SHARE)
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).thenReturn(ExportAttachmentResult.HandedOver(handover))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        export.choose(ExportAction.SHARE)
        advanceUntilIdle()

        assertNull(export.state.value.confirmation)
        assertEquals(ExportLaunch.Handover(handover), export.state.value.launch)
    }

    @Test
    fun `should say an open with failed, and a share failed, when the item is refused`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.OPEN_WITH, ExportAction.SHARE), ExportWarning.NONE))
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.OPEN_WITH))).thenReturn(ExportAttachmentResult.Refused(ExportRefusal.FAILED))
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).thenReturn(ExportAttachmentResult.Refused(ExportRefusal.NOT_AVAILABLE))

        export.open(FILE_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.OPEN_WITH)
        advanceUntilIdle()
        export.open(FILE_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SHARE)
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_export_open_failed, R.string.attachment_export_share_failed), messages)
        assertNull(export.state.value.launch)
    }

    @Test
    fun `should say nothing of a refusal while the session is locked`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.NONE))
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).thenReturn(ExportAttachmentResult.Refused(ExportRefusal.LOCKED))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        export.choose(ExportAction.SHARE)
        advanceUntilIdle()

        assertTrue(messages.isEmpty())
        assertEquals(AttachmentExportUi(), export.state.value)
    }

    @Test
    fun `should delete the copy and say so when no app opens the file`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.OPEN_WITH), ExportWarning.NONE))
        val handover = handover(ExportAction.OPEN_WITH)
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.OPEN_WITH))).thenReturn(ExportAttachmentResult.HandedOver(handover))
        export.open(FILE_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.OPEN_WITH)
        advanceUntilIdle()

        export.onLaunchFailed()
        advanceUntilIdle()

        verify(exportAttachment).invoke(ExportAttachmentRequest.Finished(handover))
        assertEquals(listOf(R.string.attachment_export_no_app), messages)
        assertEquals(AttachmentExportUi(), export.state.value)
    }

    @Test
    fun `should show the copy as preparing while it is made, and drop a tap meanwhile`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.NONE))
        val handover = handover(ExportAction.SHARE)
        val copied = CompletableDeferred<ExportAttachmentResult>()
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).doSuspendableAnswer { copied.await() }
        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        // When - Share: the copy is being made
        export.choose(ExportAction.SHARE)
        runCurrent()
        assertTrue(export.state.value.preparing)
        assertNull(export.state.value.launch)

        // When - a long press meanwhile: dropped, no second menu
        export.open(PHOTO_ITEM)
        runCurrent()
        assertNull(export.state.value.menu)

        // When - the copy is ready
        copied.complete(ExportAttachmentResult.HandedOver(handover))
        advanceUntilIdle()

        assertFalse(export.state.value.preparing)
        assertEquals(ExportLaunch.Handover(handover), export.state.value.launch)
    }

    @Test
    fun `should delete a copy that is ready after the user left the screen, and start nothing`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.NONE))
        val handover = handover(ExportAction.SHARE)
        val copied = CompletableDeferred<ExportAttachmentResult>()
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).doSuspendableAnswer { copied.await() }
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SHARE)
        runCurrent()

        // When - the user leaves for the viewer, then the copy is ready
        export.onScreenActive(false)
        copied.complete(ExportAttachmentResult.HandedOver(handover))
        advanceUntilIdle()

        // Then - the copy goes, and nothing waits to start when the user comes back
        verify(exportAttachment).invoke(ExportAttachmentRequest.Finished(handover))
        export.onScreenActive(true)
        assertEquals(AttachmentExportUi(), export.state.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `should drop what the screen had not started yet when it is left`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE, SAVED))
        val handover = handover(ExportAction.SHARE)
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).thenReturn(ExportAttachmentResult.HandedOver(handover))

        // When - a hand-off is ready to start, and the screen is left before it starts it
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SHARE)
        advanceUntilIdle()
        export.onScreenActive(false)
        advanceUntilIdle()

        // Then - its copy goes
        verify(exportAttachment).invoke(ExportAttachmentRequest.Finished(handover))
        assertNull(export.state.value.launch)

        // When - a save's picker is to start, and the screen is left before it starts it
        export.onScreenActive(true)
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SAVE)
        export.onScreenActive(false)

        // Then - no picker is raised later, and nothing is said
        assertEquals(AttachmentExportUi(), export.state.value)
        assertTrue(messages.isEmpty())
    }

    @Test
    fun `should leave a hand-off that was started alone when the other app takes the screen`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE), ExportWarning.NONE))
        val handover = handover(ExportAction.SHARE)
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).thenReturn(ExportAttachmentResult.HandedOver(handover))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SHARE)
        advanceUntilIdle()

        // When - the chooser comes up over the screen
        export.onLaunched()
        export.onScreenActive(false)
        advanceUntilIdle()

        // Then - the copy stays for the other app until it returns
        verify(exportAttachment, never()).invoke(ExportAttachmentRequest.Finished(handover))
        assertEquals(ExportLaunch.Handover(handover), export.state.value.awaiting)
    }

    @Test
    fun `should ignore a return that has no hand-off waiting for it`() = runTest {
        val export = controller()

        export.onHandoverReturned()
        export.onDocumentCreated("content://docs/1")
        advanceUntilIdle()

        verifyNoInteractions(exportAttachment)
    }

    // Save to device

    @Test
    fun `should start the document picker with the name and the type of what the bytes are, then save into the document`() = runTest {
        // Given - "report.pdf", claimed as a PDF, whose bytes are a ZIP
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.OTHER_APP, SAVED))
        whenever(exportAttachment.invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))).thenReturn(ExportAttachmentResult.Saved)
        export.open(FILE_ITEM)
        advanceUntilIdle()
        assertEquals(SAVED, export.state.value.menu?.save)

        // When - Save: no confirmation, a save stays on the device
        export.choose(ExportAction.SAVE)
        assertNull(export.state.value.confirmation)
        assertEquals(ExportLaunch.Save(ExportSaveRequest(ITEM, ZIP, "report.zip")), export.state.value.launch)

        export.onLaunched()
        export.onDocumentCreated(DOCUMENT)
        advanceUntilIdle()

        verify(exportAttachment).invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))
        assertEquals(listOf(R.string.attachment_export_saved), messages)
        assertEquals(AttachmentExportUi(), export.state.value)
    }

    @Test
    fun `should say the save failed when it is refused`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SAVED))
        whenever(exportAttachment.invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))).thenReturn(ExportAttachmentResult.Refused(ExportRefusal.FAILED))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SAVE)
        export.onLaunched()

        export.onDocumentCreated(DOCUMENT)
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_export_save_failed), messages)
    }

    @Test
    fun `should show a save as preparing while it is written`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SAVED))
        val written = CompletableDeferred<ExportAttachmentResult>()
        whenever(exportAttachment.invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))).doSuspendableAnswer { written.await() }
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SAVE)
        assertFalse("the picker is not a save in progress", export.state.value.preparing)
        export.onLaunched()

        export.onDocumentCreated(DOCUMENT)
        runCurrent()
        assertTrue(export.state.value.preparing)

        written.complete(ExportAttachmentResult.Saved)
        advanceUntilIdle()
        assertFalse(export.state.value.preparing)
        assertEquals(listOf(R.string.attachment_export_saved), messages)
    }

    @Test
    fun `should save nothing and say nothing when the user backs out of the picker`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SAVED))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SAVE)
        export.onLaunched()

        export.onDocumentCreated(null)
        advanceUntilIdle()

        verify(exportAttachment, never()).invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))
        assertTrue(messages.isEmpty())
        assertEquals(AttachmentExportUi(), export.state.value)
    }

    @Test
    fun `should say the save failed when no app creates documents`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE, SAVED))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()
        export.choose(ExportAction.SAVE)

        export.onLaunchFailed()

        assertEquals(listOf(R.string.attachment_export_save_failed), messages)
        assertEquals(AttachmentExportUi(), export.state.value)
    }

    @Test
    fun `should say it could not be opened when the use case fails unexpectedly`() = runTest {
        val export = controller()
        whenever(exportAttachment.invoke(any())).thenThrow(IllegalStateException("boom"))

        export.open(FILE_ITEM)
        advanceUntilIdle()

        assertEquals(listOf(R.string.attachment_state_unopenable), messages)
        assertNull(export.state.value.menu)
    }

    @Test
    fun `should list no Save when the options carry no document for it`() = runTest {
        // Given - Save offered without the document it would create
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SHARE, ExportAction.SAVE), ExportWarning.NONE))
        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        // Then - the menu lists only what it can start
        assertEquals(listOf(ExportAction.SHARE), export.state.value.menu?.actions)

        // When - a save is asked for anyway
        export.choose(ExportAction.SAVE)

        // Then - nothing starts
        assertNull(export.state.value.launch)
    }

    @Test
    fun `should raise no menu when Save without a document is all the item offers`() = runTest {
        val export = controller()
        offers(ExportOptions(setOf(ExportAction.SAVE), ExportWarning.NONE))

        export.open(PHOTO_ITEM)
        advanceUntilIdle()

        assertEquals(AttachmentExportUi(), export.state.value)
    }

    private fun TestScope.controller() = AttachmentExportController(
        scope = this,
        exportAttachment = exportAttachment,
        contracts = ExportHandoverContracts(contract),
        onMessage = { messages += it },
    ).also { it.onScreenActive(true) }

    private suspend fun offers(options: ExportOptions) {
        whenever(exportAttachment.invoke(ExportAttachmentRequest.Options(ITEM))).thenReturn(ExportAttachmentResult.Offered(options))
    }

    private fun handover(action: ExportAction) = ExportHandover(action, "content://com.nyx.nyxchat.export/abc", PDF, "report.pdf")

    private companion object {
        const val ITEM = "item-1"
        const val PDF = "application/pdf"
        const val ZIP = "application/zip"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/7"

        /** What a save of [FILE_ITEM] creates when its bytes are a ZIP: not its own name or claimed type. */
        val SAVED = SaveDocument("report.zip", ZIP)

        val FILE_ITEM = AttachmentUi(
            id = ITEM,
            messageId = "message-1",
            kind = AttachmentKind.FILE,
            claimedKind = AttachmentKind.FILE,
            mediaType = PDF,
            sniffedType = PDF,
            shownMediaType = PDF,
            typeMismatch = false,
            aspectRatio = null,
            durationMs = null,
            size = 184_000,
            name = "report.pdf",
            waveform = null,
            state = TransferState.AVAILABLE,
            progress = null,
            isOwn = false,
            previewRef = null,
            contentRef = null,
            actions = setOf(AttachmentAction.EXPORT),
            status = null,
        )

        val PHOTO_ITEM = FILE_ITEM.copy(
            kind = AttachmentKind.IMAGE,
            claimedKind = AttachmentKind.IMAGE,
            mediaType = "image/jpeg",
            sniffedType = "image/jpeg",
            shownMediaType = "image/jpeg",
            name = null,
            actions = setOf(AttachmentAction.OPEN, AttachmentAction.EXPORT),
        )
    }
}
