package com.nyx.nyxchat.data.attachments.view

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.nyx.nyxchat.NyxApplicationBase
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.data.attachments.crypto.NyxBlob
import com.nyx.nyxchat.data.attachments.crypto.TestJpeg
import com.nyx.nyxchat.data.attachments.decode.DecodeFailure
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.attachments.decode.DecodeResult
import com.nyx.nyxchat.data.attachments.decode.ImageSource
import com.nyx.nyxchat.data.attachments.media.TestAnimations
import com.nyx.nyxchat.data.attachments.media.TestFrame
import com.nyx.nyxchat.data.directory.DirectoryTransport
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.directory.OrgLogoFetcher
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The app's Coil ImageLoader, as `NyxApplicationBase.newImageLoader` builds it, with attachment requests
 * (`docs/protocols/attachments.md`, "On the device"): every one runs with the disk cache off whatever it asked for,
 * reaches the attachment fetcher and the isolated decoder, and leaves its bitmap in the memory
 * cache the app lock clears, unless the lock or the end of the session came while it ran. Other
 * images keep the loader's defaults.
 *
 * Hilt's injection is not run: the Application's two fields the loader reads are set by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentImageLoaderTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fake: FakeViewStore
    private lateinit var memoryCache: AttachmentMemoryCache
    private lateinit var loader: ImageLoader

    /** What the stand-in for the isolated decoder was handed: the bytes and the kind. */
    private val decoded = mutableListOf<Pair<ByteArray, DecodeKind>>()

    /** The frame decodes, counted from 1 over the test, that the stand-in refuses. */
    private val frameFailures = mutableSetOf<Int>()

    /** Runs in the stand-in once it has read the bytes, before it answers. */
    private var whileDecoding: suspend () -> Unit = {}

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        fake = FakeViewStore(folder.newFolder("no_backup"))
        memoryCache = AttachmentMemoryCache(context)
        val isolatedDecode: suspend (ImageSource, DecodeKind, Int, Int) -> DecodeResult = { source, kind, width, height ->
            decoded += source.open().use { it.readBytes() } to kind
            whileDecoding()
            if (kind == DecodeKind.ANIMATION_FRAME && frameFailures.remove(decoded.count { it.second == DecodeKind.ANIMATION_FRAME })) {
                DecodeResult.Failed(DecodeFailure.UNDECODABLE)
            } else {
                DecodeResult.Decoded(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))
            }
        }
        val decoder = IsolatedImageDecoderDecoder(sessionUsable = { fake.usable }, isolatedDecode = isolatedDecode)
        val components = AttachmentImageComponents(
            NyxAttachmentFetcher(fake.store, BlobCipher(), mainDispatcherRule.testDispatcher),
            LinkPreviewThumbFetcher(dagger.Lazy<MessageDao> { error("no database in this test") }, dagger.Lazy { SessionUsableCheck { fake.usable } }, mainDispatcherRule.testDispatcher),
            AvatarFetcher(dagger.Lazy<AvatarDao> { error("no database in this test") }, dagger.Lazy<ContactPictureDao> { error("no database in this test") }, dagger.Lazy { SessionUsableCheck { fake.usable } }, mainDispatcherRule.testDispatcher),
            decoder,
            AnimatedImageDecoder(sessionUsable = { fake.usable }, isolatedDecode = isolatedDecode, playDispatcher = mainDispatcherRule.testDispatcher),
            memoryCache,
            dagger.Lazy { SessionUsableCheck { fake.usable } },
            OrgLogoFetcher(dagger.Lazy<DirectoryTransport> { error("no directory transport in this test") }, MediatorOriginConfig("https://mediator.nyxchat.co"), mainDispatcherRule.testDispatcher),
        )
        loader = object : NyxApplicationBase() {}.apply {
            attachBaseContextForTest(context)
            attachmentImages = dagger.Lazy { components }
        }.newImageLoader(context)
    }

    @Test
    fun `an attachment request runs with the disk cache off and decodes in the isolated decoder`() = runTest(mainDispatcherRule.testDispatcher) {
        // Given - an image whose object carries padding past its content
        val content = jpegContent(100_000)
        fake.putItem(ITEM, content, paddedSize = 2L * NyxBlob.CHUNK_SIZE)

        // When - a request with the loader's defaults
        val result = loader.execute(request(AttachmentImageRef.item(ITEM)).build())

        // Then
        assertTrue("$result", result is SuccessResult)
        assertEquals(CachePolicy.DISABLED, result.request.diskCachePolicy)
        val (bytes, kind) = decoded.single()
        assertArrayEquals(content, bytes)
        assertEquals(DecodeKind.IMAGE, kind)
    }

    @Test
    fun `the first frame of an animation is decoded by the isolated decoder as a still`() = runTest(mainDispatcherRule.testDispatcher) {
        val gif = "GIF89a".toByteArray() + byteArrayOf(4, 0, 3, 0, 0, 0, 0) +
            byteArrayOf(0x2C, 0, 0, 0, 0, 4, 0, 3, 0, 0, 2, 3, 1, 2, 3, 0, 0x3B)
        fake.putItem(ITEM, gif, mediaType = "image/gif")

        val result = loader.execute(request(AttachmentImageRef.animated(ITEM, playing = false)).build())

        assertTrue("$result", result is SuccessResult)
        val (bytes, kind) = decoded.single()
        assertArrayEquals(gif, bytes)
        assertEquals(DecodeKind.IMAGE, kind)
    }

    @Test
    fun `a playing animation is decoded frame by frame in the isolated decoder and never as a whole`() = runTest(mainDispatcherRule.testDispatcher) {
        val gif = TestAnimations.gif(6, 4, repeats = 0, frames = listOf(TestFrame(0, 0, 6, 4, TestAnimations.RED, delay = 10), TestFrame(2, 1, 3, 2, TestAnimations.GREEN, delay = 10)))
        fake.putItem(ITEM, gif, mediaType = "image/gif")

        val result = loader.execute(request(AttachmentImageRef.animated(ITEM, playing = true)).build())

        assertTrue("$result", result is SuccessResult)
        assertTrue(result.image?.asDrawable(context.resources) is FrameAnimationDrawable)
        // Only the first frame so far, as its own one-frame GIF, with the frame kind
        val (still, kind) = decoded.single()
        assertEquals(DecodeKind.ANIMATION_FRAME, kind)
        assertEquals(6 to 4, result.image!!.width to result.image!!.height)
        assertTrue(still.size < gif.size)
        assertEquals("GIF89a", String(still, 0, 6, Charsets.US_ASCII))
    }

    @Test
    fun `a canvas over 4 MP shows its first frame through the isolated decoder as a still`() = runTest(mainDispatcherRule.testDispatcher) {
        val frames = listOf(TestFrame(0, 0, 2, 2, TestAnimations.RED, delay = 10), TestFrame(1, 1, 2, 2, TestAnimations.GREEN, delay = 10))
        fake.putItem(ITEM, TestAnimations.gif(2_100, 2_000, repeats = 0, frames = frames), mediaType = "image/gif")

        val result = loader.execute(request(AttachmentImageRef.animated(ITEM, playing = true)).build())

        assertTrue("$result", result is SuccessResult)
        assertTrue(result.image?.asDrawable(context.resources) !is FrameAnimationDrawable)
        assertEquals(DecodeKind.IMAGE, decoded.single().second)
    }

    @Test
    fun `an animation whose first frame the isolated decoder refuses fails the request`() = runTest(mainDispatcherRule.testDispatcher) {
        fake.putItem(ITEM, TestAnimations.gif(6, 4, repeats = 0, frames = listOf(TestFrame(0, 0, 6, 4, TestAnimations.RED, delay = 10), TestFrame(0, 0, 6, 4, TestAnimations.BLUE, delay = 10))), mediaType = "image/gif")
        frameFailures += 1

        val result = loader.execute(request(AttachmentImageRef.animated(ITEM, playing = true)).build())

        assertTrue("$result", result is ErrorResult)
        assertEquals(AttachmentViewException.Reason.UNDECODABLE, ((result as ErrorResult).throwable as AttachmentViewException).reason)
    }

    @Test
    fun `a URL model is never fetched`() = runTest(mainDispatcherRule.testDispatcher) {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(200).build())
        server.start()
        try {
            val url = server.url("/logo.png")
            val models = listOf<Any>(url.toString(), android.net.Uri.parse(url.toString()), url)

            models.forEach { model ->
                val result = loader.execute(request(model).build())

                assertTrue("$model: $result", result is ErrorResult)
            }
            assertEquals(0, server.requestCount)
        } finally {
            server.close()
        }
    }

    @Test
    fun `an attachment request that asks for the disk cache still runs without it`() = runTest(mainDispatcherRule.testDispatcher) {
        fake.thumbnails[ITEM] = TestJpeg.header(32, 24)

        val result = loader.execute(request(AttachmentImageRef.preview(ITEM)).diskCachePolicy(CachePolicy.ENABLED).build())

        assertTrue("$result", result is SuccessResult)
        assertEquals(CachePolicy.DISABLED, result.request.diskCachePolicy)
        assertEquals(DecodeKind.THUMBNAIL, decoded.single().second)
    }

    @Test
    fun `other images keep the loader's defaults and never reach the isolated decoder`() = runTest(mainDispatcherRule.testDispatcher) {
        val result = loader.execute(request(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)).build())

        assertTrue("$result", result is SuccessResult)
        assertEquals(CachePolicy.ENABLED, result.request.diskCachePolicy)
        assertEquals(emptyList<Pair<ByteArray, DecodeKind>>(), decoded)
    }

    @Test
    fun `a decoded attachment stays in the memory cache the app lock clears`() = runTest(mainDispatcherRule.testDispatcher) {
        // Given
        fake.putItem(ITEM, jpegContent(5_000))
        loader.execute(request(AttachmentImageRef.item(ITEM)).build())
        assertSame(memoryCache.cache(), loader.memoryCache)
        assertEquals(1, memoryCache.cache().keys.size)

        // When
        memoryCache.clear()

        // Then
        assertEquals(0, loader.memoryCache!!.size)
    }

    @Test
    fun `a request still decoding when the lock empties the cache keeps nothing in it and fails`() = runTest(mainDispatcherRule.testDispatcher) {
        // Given - a request that read its row before the lock, and is decoding when it comes
        fake.putItem(ITEM, jpegContent(5_000))
        val decoding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        whileDecoding = {
            decoding.complete(Unit)
            release.await()
        }
        val pending = async { loader.execute(request(AttachmentImageRef.item(ITEM)).build()) }
        decoding.await()

        // When - the lock empties the cache, then the decode finishes
        memoryCache.clear()
        release.complete(Unit)
        val result = pending.await()

        // Then
        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, ((result as ErrorResult).throwable as AttachmentViewException).reason)
        assertEquals(emptySet<Any>(), memoryCache.cache().keys)
    }

    @Test
    fun `a request that ends once the session is not usable keeps nothing in the cache`() = runTest(mainDispatcherRule.testDispatcher) {
        fake.thumbnails[ITEM] = TestJpeg.header(32, 24)
        whileDecoding = { fake.usable = false }

        val result = loader.execute(request(AttachmentImageRef.preview(ITEM)).build())

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, ((result as ErrorResult).throwable as AttachmentViewException).reason)
        assertEquals(emptySet<Any>(), memoryCache.cache().keys)
    }

    private fun request(data: Any) = ImageRequest.Builder(context)
        .data(data)
        .size(64, 48)
        .coroutineContext(mainDispatcherRule.testDispatcher)

    /** Attaches [base] the way the system attaches an Application's context, which `ImageLoader.Builder` reads. */
    private fun NyxApplicationBase.attachBaseContextForTest(base: Context) {
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(this, base)
    }

    private companion object {
        const val ITEM = "item-1"
    }
}
