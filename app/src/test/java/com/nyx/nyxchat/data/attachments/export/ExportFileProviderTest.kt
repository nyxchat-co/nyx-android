package com.nyx.nyxchat.data.attachments.export

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileNotFoundException

/**
 * The export provider (`docs/protocols/attachments.md`, "On the device"):
 * - its paths: `export_paths.xml` holds one root, `cacheDir/export/` as `cache-path` "export", so
 *   a URI can be made for a copy there and for no other file of the app;
 * - its own hold on the copies, with no session: it empties `export/` when it is created, at the
 *   start of every process, and serves a copy only while this process tracks it within its 10
 *   minutes, by every way a file is opened.
 * [com.nyx.nyxchat.MergedManifestTest] pins the provider's manifest entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ExportFileProviderTest {

    private val context get() = RuntimeEnvironment.getApplication()

    private val authority get() = ExportFileProvider.authority(context)

    private val exportDir get() = File(context.cacheDir, "export")

    private lateinit var info: ProviderInfo

    /** How long the device has been in deep sleep, which elapsedRealtime counts. */
    private var slept = 0L

    @Before
    fun setUp() {
        // The provider as the manifest declares it; the unit-test manifest leaves the app's own entries out
        info = ProviderInfo().apply {
            name = ExportFileProvider::class.java.name
            packageName = context.packageName
            authority = this@ExportFileProviderTest.authority
            exported = false
            grantUriPermissions = true
            applicationInfo = context.applicationInfo
            metaData = Bundle().apply { putInt(PATHS_META_DATA, R.xml.export_paths) }
        }
        shadowOf(context.packageManager).addOrUpdateProvider(info)
        forgetPathStrategies()
    }

    @After
    fun tearDown() {
        forgetPathStrategies()
    }

    /**
     * FileProvider keeps each authority's roots in a static cache, and each test has a cache
     * directory of its own: the roots of an earlier test would not hold this test's files.
     */
    private fun forgetPathStrategies() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }

    @Test
    fun `should hold one root, cacheDir export`() {
        val roots = mutableListOf<Triple<String, String?, String?>>()
        context.resources.getXml(R.xml.export_paths).use { parser ->
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG || parser.name == "paths") continue
                roots += Triple(parser.name, parser.getAttributeValue(null, "name"), parser.getAttributeValue(null, "path"))
            }
        }

        assertEquals(listOf(Triple("cache-path", "export", "export/")), roots)
    }

    @Test
    fun `should make the authority from the package name`() {
        assertEquals("${context.packageName}.export", authority)
    }

    @Test
    fun `should make a URI for a copy in export, by its random name`() {
        val copy = File(File(context.cacheDir, "export"), "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf")

        val uri = FileProvider.getUriForFile(context, authority, copy)

        assertEquals(Uri.parse("content://$authority/export/0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf"), uri)
    }

    @Test
    fun `should make no URI for any other file of the app`() {
        val others = listOf(
            File(context.cacheDir, "image_cache/a.jpg"),
            File(context.cacheDir, "export.pdf"),
            File(File(context.cacheDir, "export"), "../escape.pdf"),
            File(context.noBackupFilesDir, "attachments/a.nyxb"),
            File(context.noBackupFilesDir, "tmp/recording.mp4"),
            File(context.filesDir, "secrets"),
            context.getDatabasePath("nyx.db"),
        )

        others.forEach { file ->
            assertThrows(file.path, IllegalArgumentException::class.java) { FileProvider.getUriForFile(context, authority, file) }
        }
    }

    // the copies' lifetime

    @Test
    fun `should serve nothing a process that died handed out, when a kept grant starts a new one`() = runTest {
        // Given - a copy the old process handed out, within its 10 minutes when that process died
        val old = directory()
        val (copy, uri) = handedOut(old)

        // When - the other app reads again, and the system starts a new process to host the provider
        val provider = provider(directory())

        // Then
        assertFalse("the start left the copy", copy.exists())
        assertRefused(provider, uri)
    }

    @Test
    fun `should empty export when it is created, at the start of a process, and nothing outside it`() {
        // Given - what an earlier process left
        val leftover = File(exportDir, "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf").apply {
            parentFile!!.mkdirs()
            writeBytes(CONTENT)
        }
        File(File(exportDir, "nested").apply { mkdirs() }, "x").writeBytes(CONTENT)
        val outside = File(context.cacheDir, "image_cache").apply { writeBytes(CONTENT) }

        // When
        provider(directory = null)

        // Then
        assertFalse(leftover.exists())
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
        assertTrue("outside export/", outside.exists())
    }

    @Test
    fun `should serve a copy this process handed out, by every way of opening it`() = runTest {
        val directory = directory()
        val provider = provider(directory)
        val (_, uri) = handedOut(directory)

        opens(provider).forEach { (how, open) -> assertArrayEquals(how, CONTENT, open(uri)) }
    }

    @Test
    fun `should refuse a file this process did not hand out`() = runTest {
        // Given - a file in export/ after the start, which no copy of this process is
        val directory = directory()
        val provider = provider(directory)
        val file = File(exportDir, "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf").apply {
            parentFile!!.mkdirs()
            writeBytes(CONTENT)
        }

        assertRefused(provider, FileProvider.getUriForFile(context, authority, file))
    }

    @Test
    fun `should refuse a copy from its 10 minutes on, though the device slept through them and its timer has not run`() = runTest {
        // Given
        val directory = directory()
        val provider = provider(directory)
        val (copy, uri) = handedOut(directory)

        // When
        slept = ExportDirectory.TTL_MS

        // Then
        assertRefused(provider, uri)
        assertFalse(copy.exists())
    }

    @Test
    fun `should refuse a copy once its app returned or the lock swept, even under the same name`() = runTest {
        // Given
        val directory = directory()
        val provider = provider(directory)
        val (finished, finishedUri) = handedOut(directory)
        val (swept, sweptUri) = handedOut(directory)

        // When - and files take the deleted copies' names, so only the provider's check refuses them
        directory.remove(finishedUri)
        directory.sweep()
        finished.writeBytes(CONTENT)
        swept.writeBytes(CONTENT)

        // Then
        assertRefused(provider, finishedUri)
        assertRefused(provider, sweptUri)
    }

    @Test
    fun `should keep a video's open descriptor reading but refuse a player's re-open after the lock or its 10 minutes`() = runTest {
        // Given - a video copy handed out as "Open with" does, and a player that has it open
        val directory = directory()
        val provider = provider(directory)
        val (_, swept) = handedOut(directory, "mp4")
        val playingSwept = provider.openFile(swept, "r")!!

        // When - the lock sweeps it
        directory.sweep()

        // Then - what is open plays on to its end, and a seek or a resume that opens the URI again finds nothing
        assertArrayEquals(CONTENT, read(playingSwept))
        assertRefused(provider, swept)

        // Given - another one, with its player on it
        val (expired, expiredUri) = handedOut(directory, "mp4")
        val playingExpired = provider.openFile(expiredUri, "r")!!

        // When - its 10 minutes pass
        slept = ExportDirectory.TTL_MS

        // Then - the same
        assertRefused(provider, expiredUri)
        assertFalse(expired.exists())
        assertArrayEquals(CONTENT, read(playingExpired))
    }

    private fun TestScope.directory() = ExportDirectory(
        cacheDir = { context.cacheDir },
        scope = backgroundScope,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = System::currentTimeMillis,
        elapsedRealtime = { testScheduler.currentTime + slept },
    )

    /** The provider as the system creates it at the start of a process, reading [directory]. */
    private fun provider(directory: ExportDirectory?): ExportFileProvider {
        val controller = Robolectric.buildContentProvider(ExportFileProvider::class.java)
        directory?.let { exports -> controller.get().directory = { exports } }
        return controller.create(info).get()
    }

    /** A copy of [CONTENT] [directory] handed out, and its URI. */
    private fun handedOut(directory: ExportDirectory, extension: String = "pdf"): Pair<File, Uri> {
        val copy = directory.newFile(extension).apply { writeBytes(CONTENT) }
        val uri = FileProvider.getUriForFile(context, authority, copy)
        directory.track(copy, uri)
        return copy to uri
    }

    /** Every way another app's resolver opens a file of the provider, each reading it whole. */
    private fun opens(provider: ExportFileProvider): List<Pair<String, (Uri) -> ByteArray>> = listOf(
        "openFile" to { uri: Uri -> read(provider.openFile(uri, "r")!!) },
        "openFile with a signal" to { uri: Uri -> read(provider.openFile(uri, "r", null)!!) },
        "openAssetFile" to { uri: Uri -> provider.openAssetFile(uri, "r")!!.createInputStream().use { it.readBytes() } },
        "openTypedAssetFile" to { uri: Uri -> provider.openTypedAssetFile(uri, "*/*", null)!!.createInputStream().use { it.readBytes() } },
    )

    private fun assertRefused(provider: ExportFileProvider, uri: Uri) {
        opens(provider).forEach { (how, open) -> assertThrows(how, FileNotFoundException::class.java) { open(uri) } }
    }

    private fun read(descriptor: ParcelFileDescriptor): ByteArray = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }

    private companion object {
        const val PATHS_META_DATA = "android.support.FILE_PROVIDER_PATHS"
        val CONTENT = ByteArray(1_000) { (it % 251).toByte() }
    }
}
