package com.nyx.nyxchat.data.attachments.view

import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.fetch.SourceFetchResult
import coil3.request.CachePolicy
import coil3.request.Options
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.decode.DecodeKind
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.dao.ContactPictureDao
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** [AvatarFetcher]: a picture is read only while the session is usable, only as a JPEG, and a new revision is a new cache key. */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AvatarFetcherTest {

    private val jpeg = byteArrayOf(-1, -40, -1, -32, 1, 2, 3)
    private val dao: AvatarDao = mock {
        onBlocking { of("chat") } doReturn jpeg
        onBlocking { own() } doReturn byteArrayOf(1, 2, 3, 4)
    }
    private val own = byteArrayOf(-1, -40, -1, -32, 9)
    private val contactPictures: ContactPictureDao = mock { onBlocking { of("chat") } doReturn own }
    private var usable = true

    private fun fetcher() = AvatarFetcher(dagger.Lazy { dao }, dagger.Lazy { contactPictures }, dagger.Lazy { SessionUsableCheck { usable } }, Dispatchers.Unconfined)

    private fun options(diskCachePolicy: CachePolicy = CachePolicy.DISABLED) = Options(RuntimeEnvironment.getApplication(), diskCachePolicy = diskCachePolicy)

    private suspend fun fetch(ref: AvatarRef) = fetcher().create(ref, options(), mock<ImageLoader>())!!.fetch()

    @Test
    fun `should hand a chat's JPEG to the isolated decoder as the link preview kind`() = runTest {
        val result = fetch(AvatarRef("chat", 3)) as SourceFetchResult

        assertArrayEquals(jpeg, result.source.source().readByteArray())
        assertEquals(DataSource.DISK, result.dataSource)
        assertEquals(DecodeKind.LINK_PREVIEW, (result.source.metadata as AttachmentImageMetadata).kind)
    }

    @Test
    fun `should give no bytes without a usable session, and refuse bytes that are not a JPEG`() = runTest {
        usable = false
        val closed = runCatching { fetch(AvatarRef("chat", 3)) }.exceptionOrNull() as AttachmentViewException
        usable = true
        val notJpeg = runCatching { fetch(AvatarRef(null, 1)) }.exceptionOrNull() as AttachmentViewException

        assertEquals(AttachmentViewException.Reason.SESSION_CLOSED, closed.reason)
        assertEquals(AttachmentViewException.Reason.TYPE_MISMATCH, notJpeg.reason)
        assertNull(fetcher().create(AvatarRef("chat", 3), options(CachePolicy.ENABLED), mock<ImageLoader>()))
    }

    @Test
    fun `should read the user's picture for a contact from its own table, and never theirs in its place`() = runTest {
        val shown = fetch(AvatarRef("chat", 3, local = true)) as SourceFetchResult
        val missing = runCatching { fetch(AvatarRef("other", 3, local = true)) }.exceptionOrNull() as AttachmentViewException

        assertArrayEquals(own, shown.source.source().readByteArray())
        assertEquals(AttachmentViewException.Reason.MISSING, missing.reason)
    }

    @Test
    fun `should key the memory cache by whose picture it is, the chat and the revision`() {
        val keys = listOf(AvatarRef("chat", 1), AvatarRef("chat", 1, local = true), AvatarRef("chat", 2), AvatarRef("other", 1), AvatarRef(null, 1)).map { AvatarKeyer.key(it, options()) }

        assertEquals(keys.size, keys.toSet().size)
        assertTrue(AvatarKeyer.key(AvatarRef("chat", 1), options()) == AvatarKeyer.key(AvatarRef("chat", 1), options()))
        assertNotEquals(keys[0], keys[1])
    }
}
