package com.nyx.nyxchat.ui.share

import android.content.Intent
import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What "Share to Nyx" accepts from another app's intent, which is untrusted input. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ShareIntentParserTest {

    private fun parse(intent: Intent?, types: Map<String, String> = emptyMap()) = ShareIntentParser.parse(intent, OWN_PACKAGE, claimedType = { types[it.toString()] })

    private fun parse(intent: Intent?, canRead: (Uri) -> Boolean = { true }, isOwnProvider: (String) -> Boolean = { false }) = ShareIntentParser.parse(intent, OWN_PACKAGE, { null }, canRead, isOwnProvider)

    private fun send(stream: Uri? = null, text: CharSequence? = null, type: String? = "image/*") = Intent(Intent.ACTION_SEND).apply {
        this.type = type
        stream?.let { putExtra(Intent.EXTRA_STREAM, it) }
        text?.let { putExtra(Intent.EXTRA_TEXT, it) }
    }

    private fun sendMultiple(uris: List<Uri>, type: String? = "image/*") = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        this.type = type
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }

    @Test
    fun `should take one content URI of a SEND and route an image to the photo path`() {
        val content = parse(send(Uri.parse("content://media/external/images/1")))

        assertEquals(listOf("content://media/external/images/1"), content?.media)
        assertEquals(emptyList<String>(), content?.documents)
        assertNull(content?.text)
    }

    @Test
    fun `should route by the provider's claimed type, a video to the photo path and a pdf to documents`() {
        val video = Uri.parse("content://media/external/video/2")
        val pdf = Uri.parse("content://com.example.docs/files/a.pdf")

        val content = parse(
            sendMultiple(listOf(video, pdf), type = "*/*"),
            types = mapOf(video.toString() to "video/mp4", pdf.toString() to "application/pdf"),
        )

        assertEquals(listOf(video.toString()), content?.media)
        assertEquals(listOf(pdf.toString()), content?.documents)
    }

    @Test
    fun `should fall back to the intent's type when the provider names none`() {
        val content = parse(send(Uri.parse("content://com.example.docs/files/1"), type = "application/pdf"))

        assertEquals(emptyList<String>(), content?.media)
        assertEquals(listOf("content://com.example.docs/files/1"), content?.documents)
    }

    @Test
    fun `should treat a provider that throws when asked its type as a document`() {
        val uri = Uri.parse("content://com.example.docs/files/1")

        val content = ShareIntentParser.parse(send(uri, type = "image/png"), OWN_PACKAGE, claimedType = { throw SecurityException() })

        assertEquals(listOf(uri.toString()), content?.documents)
    }

    @Test
    fun `should take the URIs of a SEND_MULTIPLE in order, each once`() {
        val a = Uri.parse("content://media/external/images/1")
        val b = Uri.parse("content://media/external/images/2")

        val content = parse(sendMultiple(listOf(a, b, a)))

        assertEquals(listOf(a.toString(), b.toString()), content?.media)
    }

    @Test
    fun `should cap the items at the composer's selection limit`() {
        val uris = (1..25).map { Uri.parse("content://media/external/images/$it") }

        val content = parse(sendMultiple(uris))

        assertEquals(SendAttachmentsUseCase.MAX_ITEMS, content?.media?.size)
        assertEquals(uris.take(SendAttachmentsUseCase.MAX_ITEMS).map { it.toString() }, content?.media)
    }

    @Test
    fun `should refuse file URIs`() {
        assertNull(parse(send(Uri.parse("file:///sdcard/Download/a.jpg"))))
        assertNull(parse(send(Uri.parse("file:///data/data/$OWN_PACKAGE/databases/nyx.db"))))
    }

    @Test
    fun `should refuse URIs that are not content, whatever else they look like`() {
        assertNull(parse(send(Uri.parse("http://example.com/a.jpg"))))
        assertNull(parse(send(Uri.parse("intent:#Intent;end"))))
        assertNull(parse(send(Uri.parse("/sdcard/a.jpg"))))
    }

    @Test
    fun `should refuse the app's own providers and their sub-authorities`() {
        assertNull(parse(send(Uri.parse("content://$OWN_PACKAGE.export/export/secret.bin"))))
        assertNull(parse(send(Uri.parse("content://$OWN_PACKAGE/anything"))))
        assertNull(parse(send(Uri.parse("content://${OWN_PACKAGE.uppercase()}.export/export/secret.bin"))))
    }

    @Test
    fun `should refuse a URI that names another user's provider`() {
        assertNull(parse(send(Uri.parse("content://10@media/external/images/1"))))
        assertNull(parse(send(Uri.parse("content://x@$OWN_PACKAGE.export/export/a"))))
    }

    @Test
    fun `should refuse a URI with no authority or an oversized one`() {
        assertNull(parse(send(Uri.parse("content:///path"))))
        assertNull(parse(send(Uri.parse("content://media/" + "a".repeat(ShareIntentParser.MAX_URI_CHARS)))))
    }

    @Test
    fun `should keep the acceptable URIs of a list and drop the rest`() {
        val good = Uri.parse("content://media/external/images/1")

        val content = parse(sendMultiple(listOf(Uri.parse("file:///a"), good, Uri.parse("content://$OWN_PACKAGE.export/x"))))

        assertEquals(listOf(good.toString()), content?.media)
    }

    @Test
    fun `should refuse a stream this process holds no read grant for`() {
        val unreadable = Uri.parse("content://com.android.contacts/contacts/1")
        val readable = Uri.parse("content://media/external/images/1")

        assertNull(parse(send(unreadable), canRead = { false }))
        assertEquals(
            listOf(readable.toString()),
            parse(sendMultiple(listOf(unreadable, readable)), canRead = { it == readable })?.media,
        )
    }

    @Test
    fun `should refuse a stream whose check throws`() {
        assertNull(parse(send(Uri.parse("content://media/external/images/1")), canRead = { throw SecurityException() }))
    }

    @Test
    fun `should refuse an authority the app's own package declares a provider for, whatever its name`() {
        assertNull(parse(send(Uri.parse("content://androidx.core.content.FileProvider/x")), isOwnProvider = { it == "androidx.core.content.FileProvider" }))
        assertEquals(1, parse(send(Uri.parse("content://media/external/images/1")), isOwnProvider = { false })?.media?.size)
    }

    @Test
    fun `should take the text of a plain text share`() {
        val content = parse(send(text = "https://example.com read this", type = "text/plain"))

        assertEquals("https://example.com read this", content?.text)
        assertEquals(emptyList<String>(), content?.media)
        assertEquals(emptyList<String>(), content?.documents)
    }

    @Test
    fun `should take both the stream and the text of a share that has both`() {
        val uri = Uri.parse("content://media/external/images/1")

        val content = parse(send(uri, text = "look"))

        assertEquals(listOf(uri.toString()), content?.media)
        assertEquals("look", content?.text)
    }

    @Test
    fun `should take the text when the only stream was refused`() {
        val content = parse(send(Uri.parse("file:///a"), text = "still here", type = "text/plain"))

        assertEquals("still here", content?.text)
        assertEquals(emptyList<String>(), content?.media)
    }

    @Test
    fun `should cap a very long text`() {
        val content = parse(send(text = "x".repeat(ShareIntentParser.MAX_TEXT_CHARS * 3), type = "text/plain"))

        assertEquals(ShareIntentParser.MAX_TEXT_CHARS, content?.text?.length)
    }

    @Test
    fun `should refuse a text with a contact verification link in it`() {
        val link = com.nyx.nyxchat.domain.control.VerifyLinkCodec.encode("did:peer:2.Ez6LSmine", "did:peer:2.Ez6LStheirs")

        assertNull(parse(send(text = link, type = "text/plain")))
        assertNull(parse(send(text = "verify us: $link thanks", type = "text/plain")))
    }

    @Test
    fun `should treat a blank text as nothing`() {
        assertNull(parse(send(text = "  \n ", type = "text/plain")))
    }

    @Test
    fun `should return null for no intent, another action or an empty share`() {
        assertNull(parse(null))
        assertNull(parse(Intent(Intent.ACTION_VIEW, Uri.parse("content://media/external/images/1"))))
        assertNull(parse(Intent(Intent.ACTION_MAIN)))
        assertNull(parse(Intent(Intent.ACTION_SEND).setType("text/plain")))
        assertNull(parse(Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")))
    }

    @Test
    fun `should ignore ClipData and extras other than the stream and the text`() {
        val uri = Uri.parse("content://media/external/images/1")
        val intent = Intent(Intent.ACTION_SEND).setType("image/*")
        intent.clipData = android.content.ClipData.newRawUri("", uri)
        intent.putExtra(Intent.EXTRA_SUBJECT, "subject")
        intent.putExtra("android.intent.extra.INITIAL_INTENTS", "x")

        assertNull(parse(intent))
    }

    @Test
    fun `should ignore a stream of the wrong type instead of failing`() {
        val intent = Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, "content://media/external/images/1")

        assertNull(parse(intent))
    }

    @Test
    fun `should ignore a list of the wrong element type instead of failing`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            .putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf("content://media/external/images/1", "b"))

        assertNull(parse(intent))
    }

    @Test
    fun `should never put a URI or the text in the string form of what it returns`() {
        val content = parse(send(Uri.parse("content://media/external/images/1"), text = "secret words"))

        assertEquals("SharedContent(media=1, documents=0, hasText=true)", content.toString())
    }

    private companion object {
        const val OWN_PACKAGE = "com.nyx.nyxchat"
    }
}
