package com.nyx.nyxchat.data.attachments.export

import android.net.Uri
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.constants.AppConstants
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [ExportDirectory] (`docs/protocols/attachments.md`, "On the device"): `cacheDir/export/` holds each copy under a
 * random name, and a copy goes 10 minutes after it was handed out on elapsedRealtime (its timer,
 * which reads that clock again after a deep sleep, and [ExportDirectory.expire] for whatever a
 * timer missed), when the other app returns ([ExportDirectory.remove]), at the lock and the next
 * PIN ([ExportDirectory.sweep]), and at the start of the next process
 * ([ExportDirectory.emptyAtStart]). The provider serves only a copy this process tracks within its
 * 10 minutes ([ExportDirectory.isServable]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ExportDirectoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var cacheDir: File
    private var now = NOW

    /** How long the device has been in deep sleep: elapsedRealtime counts it, the test's virtual time does not. */
    private var slept = 0L

    @Before
    fun setUp() {
        cacheDir = folder.newFolder("cache")
    }

    private fun TestScope.directory() = ExportDirectory(
        cacheDir = { cacheDir },
        scope = backgroundScope,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = { now },
        elapsedRealtime = { BOOT + testScheduler.currentTime + slept },
    )

    private val exportDir get() = File(cacheDir, "export")

    @Test
    fun `should name each copy at random under cacheDir export, with the extension asked for`() = runTest {
        val directory = directory()

        val first = directory.newFile("pdf")
        val second = directory.newFile("pdf")
        val bare = directory.newFile(null)

        assertEquals(exportDir, first.parentFile)
        assertTrue(RANDOM_NAME.matches(first.name))
        assertTrue(first.name.endsWith(".pdf"))
        assertNotEquals(first.name, second.name)
        assertTrue(RANDOM_BARE_NAME.matches(bare.name))
    }

    @Test
    fun `should delete a copy when the other app returns, and nothing for a URI it did not hand out`() = runTest {
        // Given
        val directory = directory()
        val file = written(directory, "pdf")
        val other = written(directory, "txt")
        directory.track(file, uriFor(file))
        directory.track(other, uriFor(other))

        // When
        val unknown = directory.remove(Uri.parse("content://$AUTHORITY/export/${file.name}x"))
        val removed = directory.remove(uriFor(file))

        // Then
        assertFalse(unknown)
        assertTrue(removed)
        assertFalse(file.exists())
        assertTrue(other.exists())
        assertFalse("removed twice", directory.remove(uriFor(file)))
    }

    @Test
    fun `should delete a copy 10 minutes after it was written`() = runTest {
        // Given
        val directory = directory()
        val file = written(directory, "pdf")
        directory.track(file, uriFor(file))

        // When - a moment before the 10 minutes
        advanceTimeBy(ExportDirectory.TTL_MS - 1)
        runCurrent()

        // Then
        assertTrue(file.exists())

        // When - the 10 minutes
        advanceTimeBy(2)
        runCurrent()

        // Then
        assertFalse(file.exists())
        assertFalse(directory.remove(uriFor(file)))
    }

    @Test
    fun `should delete a copy within one recheck of waking, when the device slept past its 10 minutes`() = runTest {
        // Given - a copy handed out a minute ago
        val directory = directory()
        val file = written(directory, "pdf")
        directory.track(file, uriFor(file))
        advanceTimeBy(60_000)

        // When - the device sleeps 10 minutes, which delay does not count
        slept = ExportDirectory.TTL_MS

        // Then - the timer has not run yet
        assertTrue(file.exists())

        // When - one recheck of awake time
        advanceTimeBy(AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS)
        runCurrent()

        // Then - well before 10 minutes of awake time
        assertFalse(file.exists())
        assertFalse(directory.remove(uriFor(file)))
    }

    @Test
    fun `should serve a copy it handed out, and none it did not`() = runTest {
        // Given - one copy handed out, one written and never handed out, as an earlier process's
        val directory = directory()
        val handedOut = written(directory, "pdf")
        directory.track(handedOut, uriFor(handedOut))
        val untracked = written(directory, "pdf")

        // Then
        assertTrue(directory.isServable(uriFor(handedOut)))
        assertFalse(directory.isServable(uriFor(untracked)))
        assertFalse(directory.isServable(Uri.parse("content://$AUTHORITY/export/${handedOut.name}x")))
        assertTrue("a check deletes nothing in its time", handedOut.exists() && untracked.exists())
    }

    @Test
    fun `should refuse a copy from its 10 minutes on, and delete it before its timer runs`() = runTest {
        // Given
        val directory = directory()
        val file = written(directory, "pdf")
        directory.track(file, uriFor(file))

        // When - a moment before the 10 minutes, all of them asleep
        slept = ExportDirectory.TTL_MS - 1

        // Then
        assertTrue(directory.isServable(uriFor(file)))

        // When - the 10 minutes
        slept = ExportDirectory.TTL_MS

        // Then - refused and deleted at once, with no virtual time for its timer
        assertFalse(directory.isServable(uriFor(file)))
        assertFalse(file.exists())
        assertFalse("its tracking stayed", directory.remove(uriFor(file)))
    }

    @Test
    fun `should serve no copy once the other app returned or the lock swept`() = runTest {
        // Given
        val directory = directory()
        val finished = written(directory, "pdf")
        directory.track(finished, uriFor(finished))
        val swept = written(directory, "txt")
        directory.track(swept, uriFor(swept))

        // When
        directory.remove(uriFor(finished))
        directory.sweep()

        // Then - nor a file that takes a deleted copy's name
        finished.writeBytes(byteArrayOf(1))
        assertFalse(directory.isServable(uriFor(finished)))
        assertFalse(directory.isServable(uriFor(swept)))
    }

    @Test
    fun `should expire a copy past its 10 minutes on elapsedRealtime, whatever its write time says`() = runTest {
        // Given - copies whose write times are fresh, as after the wall clock was wound back
        val directory = directory()
        val first = written(directory, "pdf").apply { setLastModified(NOW) }
        directory.track(first, uriFor(first))
        advanceTimeBy(60_000)
        val later = written(directory, "txt").apply { setLastModified(NOW) }
        directory.track(later, uriFor(later))

        // When - 10 minutes since the first, asleep, and expire runs before any timer
        slept = ExportDirectory.TTL_MS - 60_000
        directory.expire()

        // Then
        assertFalse(first.exists())
        assertFalse("its tracking stayed", directory.remove(uriFor(first)))
        assertTrue(later.exists())
        assertTrue(directory.isServable(uriFor(later)))
    }

    @Test
    fun `should empty export at the start of a process, and nothing outside it`() {
        // Given - what an earlier process left
        val leftover = File(exportDir, "0e5b7a52-0d3c-4a43-a0a6-6b5f7d0a3c11.pdf").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        val nested = File(exportDir, "nested").apply { mkdirs() }
        File(nested, "x").writeBytes(byteArrayOf(1))
        val outside = File(cacheDir, "image_cache").apply { writeBytes(byteArrayOf(1)) }

        // When
        ExportDirectory.emptyAtStart(cacheDir)

        // Then
        assertFalse(leftover.exists())
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
        assertTrue(outside.exists())
    }

    @Test
    fun `should empty a start's export that was never created`() {
        ExportDirectory.emptyAtStart(cacheDir)

        assertFalse(exportDir.exists())
    }

    @Test
    fun `should stop a copy's timer once the other app returned`() = runTest {
        // Given - a copy handed out and finished, and a new copy that happens to take its place
        val directory = directory()
        val file = written(directory, "pdf")
        directory.track(file, uriFor(file))
        directory.remove(uriFor(file))
        file.writeBytes(byteArrayOf(1))

        // When
        advanceTimeBy(ExportDirectory.TTL_MS + 1)
        runCurrent()

        // Then - the finished copy's timer deleted nothing
        assertTrue(file.exists())
    }

    @Test
    fun `should expire every file written 10 minutes ago or longer, tracked or left by an earlier process`() = runTest {
        // Given
        val directory = directory()
        val old = written(directory, "pdf").apply { setLastModified(NOW - ExportDirectory.TTL_MS - 1_000) }
        directory.track(old, uriFor(old))
        val leftover = written(directory, "txt").apply { setLastModified(NOW - ExportDirectory.TTL_MS) }
        val fresh = written(directory, "jpg").apply { setLastModified(NOW - ExportDirectory.TTL_MS + 60_000) }

        // When
        directory.expire()

        // Then
        assertFalse(old.exists())
        assertFalse(leftover.exists())
        assertTrue(fresh.exists())
        assertFalse("its tracking stayed", directory.remove(uriFor(old)))
    }

    @Test
    fun `should sweep everything in export, tracked or not, and stop the timers`() = runTest {
        // Given
        val directory = directory()
        val tracked = written(directory, "pdf")
        directory.track(tracked, uriFor(tracked))
        val leftover = written(directory, "txt")
        val nested = File(exportDir, "nested").apply { mkdirs() }
        File(nested, "x").writeBytes(byteArrayOf(1))
        val outside = File(cacheDir, "image_cache").apply { writeBytes(byteArrayOf(1)) }

        // When
        directory.sweep()

        // Then
        assertEquals(emptyList<String>(), exportDir.list().orEmpty().toList())
        assertTrue("outside export/", outside.exists())
        assertFalse(directory.remove(uriFor(tracked)))

        // When - the timer's time comes
        tracked.writeBytes(byteArrayOf(1))
        advanceTimeBy(ExportDirectory.TTL_MS + 1)
        runCurrent()

        // Then - the swept copy's timer deleted nothing
        assertTrue(tracked.exists())
    }

    @Test
    fun `should empty export off the caller's thread as sweep does`() = runTest {
        val directory = directory()
        val file = written(directory, "pdf")

        directory.empty()

        assertFalse(file.exists())
    }

    @Test
    fun `should sweep a directory that was never created`() = runTest {
        directory().sweep()
        directory().expire()

        assertFalse(exportDir.exists())
    }

    private fun written(directory: ExportDirectory, extension: String?): File = directory.newFile(extension).apply { writeBytes(ByteArray(16) { 7 }) }

    private fun uriFor(file: File): Uri = Uri.parse("content://$AUTHORITY/export/${file.name}")

    private companion object {
        const val AUTHORITY = "com.nyx.nyxchat.export"
        const val NOW = 1_800_000_000_000L
        const val BOOT = 3_600_000L
        val RANDOM_NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.pdf")
        val RANDOM_BARE_NAME = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
