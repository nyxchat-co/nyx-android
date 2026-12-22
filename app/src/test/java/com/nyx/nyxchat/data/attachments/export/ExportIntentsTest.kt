package com.nyx.nyxchat.data.attachments.export

import android.content.Intent
import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [ExportIntents] and [ExportHandoverContract] (`docs/protocols/attachments.md`, "On the device"): "Open with" is an
 * `ACTION_VIEW` of the copy's URI with the claimed type, "Share" an `ACTION_SEND` carrying it as
 * its stream, each granting read access for that one intent and nothing else: no write or
 * persistable grant, no text, no subject, no title.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ExportIntentsTest {

    @Test
    fun `should open with an ACTION_VIEW of the URI and the claimed type, granting read only`() {
        val intent = ExportIntents.openWith(URI, PDF)

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(URI, intent.data)
        assertEquals(PDF, intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNull(intent.extras)
        assertNull(intent.component)
    }

    @Test
    fun `should open a video with an ACTION_VIEW of the URI as video mp4, granting read to that one intent only`() {
        val context = RuntimeEnvironment.getApplication()

        val intent = ExportHandoverContract.createIntent(context, ExportHandover(ExportAction.OPEN_WITH, URI.toString(), "video/mp4", "video"))

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(URI, intent.data)
        assertEquals("video/mp4", intent.type)
        // Read only: no write, no persistable and no prefix grant, no task flag that would outlive the intent
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNull(intent.extras)
        assertNull(intent.component)
        assertNull(intent.clipData)
    }

    @Test
    fun `should share an ACTION_SEND carrying the URI as its stream and nothing else, granting read only`() {
        val intent = ExportIntents.share(URI, JPEG)

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertNull(intent.data)
        assertEquals(JPEG, intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals(setOf(Intent.EXTRA_STREAM), intent.extras!!.keySet())
        @Suppress("DEPRECATION")
        assertEquals(URI, intent.extras!!.getParcelable<Uri>(Intent.EXTRA_STREAM))
        assertEquals(1, intent.clipData!!.itemCount)
        assertEquals(URI, intent.clipData!!.getItemAt(0).uri)
        assertNull(intent.clipData!!.getItemAt(0).text)
        assertNull(intent.component)
    }

    @Test
    fun `should start open with as itself and share through the chooser, the grant carried over`() {
        val context = RuntimeEnvironment.getApplication()

        val openWith = ExportHandoverContract.createIntent(context, ExportHandover(ExportAction.OPEN_WITH, URI.toString(), PDF, "report.pdf"))
        val share = ExportHandoverContract.createIntent(context, ExportHandover(ExportAction.SHARE, URI.toString(), JPEG, "file"))

        assertEquals(Intent.ACTION_VIEW, openWith.action)
        assertEquals(URI, openWith.data)
        assertEquals(PDF, openWith.type)
        assertEquals(Intent.ACTION_CHOOSER, share.action)
        @Suppress("DEPRECATION")
        val target = share.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, target.action)
        assertEquals(JPEG, target.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(0, share.flags and (Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertEquals(URI, share.clipData!!.getItemAt(0).uri)
        assertNull("the chooser carries a title", share.getCharSequenceExtra(Intent.EXTRA_TITLE))
    }

    @Test
    fun `should start no save as a hand-off`() {
        val context = RuntimeEnvironment.getApplication()

        assertThrows(IllegalArgumentException::class.java) {
            ExportHandoverContract.createIntent(context, ExportHandover(ExportAction.SAVE, URI.toString(), PDF, "report.pdf"))
        }
    }

    private companion object {
        val URI: Uri = Uri.parse("content://com.nyx.nyxchat.export/export/0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf")
        const val PDF = "application/pdf"
        const val JPEG = "image/jpeg"
    }
}
