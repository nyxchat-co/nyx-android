package com.nyx.nyxchat.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportOptions
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verifyBlocking
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The screen's half of an export (`docs/protocols/attachments.md`, "On the device"), composed over a registry that records
 * what is launched and hands results back: a ready hand-off is launched once with its
 * [ExportHandover] and its copy goes when the other app returns or when no app takes it, a save
 * starts the document picker and saves into the document it returns, a copy or a save shows as
 * preparing, and nothing is launched once the screen is no longer resumed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentExportHostTest {

    private val exportAttachment: ExportAttachmentUseCase = mock()
    private val messages = mutableListOf<Int>()
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val registry = RecordingRegistry()
    private val screen = TestScreenLifecycle()

    private val handoverContract = object : ActivityResultContract<ExportHandover, Unit>() {
        override fun createIntent(context: Context, input: ExportHandover): Intent = Intent(Intent.ACTION_SEND)

        override fun parseResult(resultCode: Int, intent: Intent?) = Unit
    }

    private val export = AttachmentExportController(
        scope = scope,
        exportAttachment = exportAttachment,
        contracts = ExportHandoverContracts(handoverContract),
        onMessage = { messages += it },
    )

    @After
    fun tearDown() {
        scope.cancel()
    }

    // The hand-off

    @Test
    fun `should launch a ready hand-off once, and delete its copy when the other app returns`() {
        val handover = handover(ExportAction.SHARE)
        stubHandOver(ExportAction.SHARE, ExportAttachmentResult.HandedOver(handover))

        host().use { host ->
            choose(host, ExportAction.SHARE)

            // Then - launched once with the hand-off, and waiting for it
            assertEquals(listOf<Any?>(handover), registry.launched.map { it.input })
            assertNull(export.state.value.launch)
            assertEquals(ExportLaunch.Handover(handover), export.state.value.awaiting)
            verifyBlocking(exportAttachment, never()) { invoke(ExportAttachmentRequest.Finished(handover)) }

            // When - the other app returns, whatever it answers
            assertTrue(registry.dispatchResult(registry.launched.single().requestCode, Activity.RESULT_CANCELED, null))
            host.settle()

            // Then - the copy goes
            verifyBlocking(exportAttachment) { invoke(ExportAttachmentRequest.Finished(handover)) }
            assertEquals(AttachmentExportUi(), export.state.value)
            assertEquals(1, registry.launched.size)
        }
    }

    @Test
    fun `should delete the copy and say so when no app takes the hand-off`() {
        val handover = handover(ExportAction.OPEN_WITH)
        stubHandOver(ExportAction.OPEN_WITH, ExportAttachmentResult.HandedOver(handover))
        registry.failure = ActivityNotFoundException()

        host().use { host ->
            choose(host, ExportAction.OPEN_WITH)

            verifyBlocking(exportAttachment) { invoke(ExportAttachmentRequest.Finished(handover)) }
            assertEquals(listOf(R.string.attachment_export_no_app), messages)
            assertEquals(AttachmentExportUi(), export.state.value)
        }
    }

    @Test
    fun `should show the copy as preparing until it is ready`() {
        val handover = handover(ExportAction.SHARE)
        val copied = CompletableDeferred<ExportAttachmentResult>()
        runBlocking {
            whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).doSuspendableAnswer { copied.await() }
        }

        host().use { host ->
            choose(host, ExportAction.SHARE)
            assertTrue(host.hasText(PREPARING))
            assertTrue(registry.launched.isEmpty())

            copied.complete(ExportAttachmentResult.HandedOver(handover))
            host.settle()

            assertFalse(host.hasText(PREPARING))
            assertEquals(listOf<Any?>(handover), registry.launched.map { it.input })
        }
    }

    @Test
    fun `should launch nothing for a copy that is ready after the screen was left, and delete it`() {
        val handover = handover(ExportAction.SHARE)
        val copied = CompletableDeferred<ExportAttachmentResult>()
        runBlocking {
            whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, ExportAction.SHARE))).doSuspendableAnswer { copied.await() }
        }

        host().use { host ->
            choose(host, ExportAction.SHARE)

            // When - another screen comes over this one, then the copy is ready
            screen.registry.currentState = Lifecycle.State.STARTED
            host.settle()
            copied.complete(ExportAttachmentResult.HandedOver(handover))
            host.settle()

            // When - the user comes back
            screen.registry.currentState = Lifecycle.State.RESUMED
            host.settle()

            // Then - nothing comes up unasked, and the copy is gone
            assertTrue(registry.launched.isEmpty())
            verifyBlocking(exportAttachment) { invoke(ExportAttachmentRequest.Finished(handover)) }
            assertEquals(AttachmentExportUi(), export.state.value)
        }
    }

    // The save

    @Test
    fun `should start the document picker for a save, and save into the document it returns`() {
        val document = Uri.parse(DOCUMENT)
        runBlocking {
            whenever(exportAttachment.invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT))).thenReturn(ExportAttachmentResult.Saved)
        }

        host().use { host ->
            choose(host, ExportAction.SAVE)

            // The picker is asked for what the bytes are, not for the item's name and claimed type
            assertEquals(listOf<Any?>(ExportSaveRequest(ITEM, ZIP, "report.zip")), registry.launched.map { it.input })
            val intent = SaveDocumentContract.createIntent(RuntimeEnvironment.getApplication(), registry.launched.single().input as ExportSaveRequest)
            assertEquals(ZIP, intent.type)
            assertEquals("report.zip", intent.getStringExtra(Intent.EXTRA_TITLE))
            assertTrue(registry.dispatchResult(registry.launched.single().requestCode, Activity.RESULT_OK, Intent().setData(document)))
            host.settle()

            verifyBlocking(exportAttachment) { invoke(ExportAttachmentRequest.Save(ITEM, DOCUMENT)) }
            assertEquals(listOf(R.string.attachment_export_saved), messages)
            assertEquals(AttachmentExportUi(), export.state.value)
        }
    }

    @Test
    fun `the document picker is asked for the save's type and suggested name, and returns only a created document`() {
        val intent = SaveDocumentContract.createIntent(RuntimeEnvironment.getApplication(), ExportSaveRequest(ITEM, PDF, "report.pdf"))

        assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
        assertEquals(PDF, intent.type)
        assertEquals("report.pdf", intent.getStringExtra(Intent.EXTRA_TITLE))

        // Bytes off the gateway's list: a .bin of no type
        val unknown = SaveDocumentContract.createIntent(RuntimeEnvironment.getApplication(), ExportSaveRequest(ITEM, "application/octet-stream", "invoice.bin"))
        assertEquals("application/octet-stream", unknown.type)
        assertEquals("invoice.bin", unknown.getStringExtra(Intent.EXTRA_TITLE))

        val document = Uri.parse(DOCUMENT)
        assertEquals(document, SaveDocumentContract.parseResult(Activity.RESULT_OK, Intent().setData(document)))
        assertNull(SaveDocumentContract.parseResult(Activity.RESULT_CANCELED, Intent().setData(document)))
        assertNull(SaveDocumentContract.parseResult(Activity.RESULT_OK, null))
    }

    private fun host() = ComposeSemanticsHost {
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides registry.owner,
            LocalLifecycleOwner provides screen,
        ) {
            MyApplicationTheme {
                AttachmentExportHost(export = export)
            }
        }
    }

    /**
     * Raises the menu of the file and picks [action] from it, as the user would. A save of it
     * creates "report.zip", as the data layer names "report.pdf" whose bytes are a ZIP.
     */
    private fun choose(host: ComposeSemanticsHost, action: ExportAction) {
        runBlocking {
            whenever(exportAttachment.invoke(ExportAttachmentRequest.Options(ITEM)))
                .thenReturn(ExportAttachmentResult.Offered(ExportOptions(setOf(action), ExportWarning.NONE, SaveDocument("report.zip", ZIP).takeIf { action == ExportAction.SAVE })))
        }
        export.open(FILE_ITEM)
        host.settle()
        export.choose(action)
        host.settle()
    }

    private fun stubHandOver(action: ExportAction, result: ExportAttachmentResult) = runBlocking {
        whenever(exportAttachment.invoke(ExportAttachmentRequest.HandOver(ITEM, action))).thenReturn(result)
    }

    private fun handover(action: ExportAction) = ExportHandover(action, "content://com.nyx.nyxchat.export/abc", PDF, "report.pdf")

    /** A registry that records each launch, or fails it with [failure], instead of starting an activity. */
    private class RecordingRegistry : ActivityResultRegistry() {
        data class Launched(val requestCode: Int, val input: Any?)

        val launched = mutableListOf<Launched>()
        var failure: RuntimeException? = null

        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this@RecordingRegistry
        }

        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            failure?.let { throw it }
            launched += Launched(requestCode, input)
        }
    }

    /** The screen's own lifecycle, resumed until a test moves it. */
    private class TestScreenLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }

        override val lifecycle: Lifecycle get() = registry
    }

    private companion object {
        const val ITEM = "item-1"
        const val PDF = "application/pdf"
        const val ZIP = "application/zip"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/7"
        const val PREPARING = "Preparing…"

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
    }
}
