package com.nyx.nyxchat.desktop.update

import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val NAME = "Nyx-2.0.0-macos-arm64.zip"
private const val CHUNK = UpdateDownloader.CHUNK_BYTES.toInt()

class UpdateDownloaderTest {
    private val updates = SignedUpdates()
    private val mediator = FakeMediator()
    private val folder = File(Files.createTempDirectory("nyx-update").toFile(), "updates")
    private val content = Random(7).nextBytes(2 * CHUNK + 100)

    init {
        mediator.files["desktop.json"] = updates.manifest(content)
        mediator.files[NAME] = content
    }

    @AfterTest
    fun tearDown() {
        mediator.close()
        folder.parentFile.deleteRecursively()
    }

    private fun downloader() = UpdateDownloader(
        transport = mediator.transport(),
        verifier = updates.verifier,
        folder = folder,
        system = TEST_SYSTEM,
        runningBuild = 100,
        now = { Instant.parse("2027-01-02T00:00:00Z").toEpochMilli() },
        retryPausesMs = listOf(0L, 0L),
    )

    private fun ranges() = mediator.asked.filter { it.path.endsWith(NAME) }.map { it.range }

    private val part get() = File(folder, NAME + PART_SUFFIX)
    private val target get() = File(folder, NAME)

    @Test
    fun `a file comes in ranges and takes its name once it is whole`() = runTest {
        val file = downloader().fetch(101)

        assertEquals(target, file)
        assertContentEquals(content, file.readBytes())
        assertFalse(part.exists())
        assertEquals(listOf("bytes=0-${CHUNK - 1}", "bytes=$CHUNK-${2 * CHUNK - 1}", "bytes=${2 * CHUNK}-${content.size - 1}"), ranges())
    }

    @Test
    fun `a download that was cut goes on from the byte it reached`() = runTest {
        var cut = false
        mediator.instead = { exchange ->
            val second = exchange.requestHeaders.getFirst("Range") == "bytes=$CHUNK-${2 * CHUNK - 1}"
            if (second && !cut) {
                cut = true
                mediator.answer(exchange, 206, content.copyOfRange(CHUNK, CHUNK + 1000), "bytes $CHUNK-${2 * CHUNK - 1}/${content.size}", declared = CHUNK.toLong())
                true
            } else {
                false
            }
        }

        assertContentEquals(content, downloader().fetch(101).readBytes())
        assertEquals("bytes=${CHUNK + 1000}-${content.size - 1}", ranges()[2])
    }

    @Test
    fun `the part of an earlier run is where the next one starts`() = runTest {
        folder.mkdirs()
        part.writeBytes(content.copyOf(2 * CHUNK))

        assertContentEquals(content, downloader().fetch(101).readBytes())
        assertEquals(listOf("bytes=${2 * CHUNK}-${content.size - 1}"), ranges())
    }

    @Test
    fun `an answer that is not the range asked for is refused and nothing of it is kept`() = runTest {
        val asked = "bytes 0-${CHUNK - 1}/${content.size}"
        val first = content.copyOf(CHUNK)
        val answers = listOf<Triple<Int, String?, ByteArray>>(
            Triple(200, null, content),
            Triple(206, asked, content.copyOf(CHUNK + 1)),
            Triple(206, "bytes 1-$CHUNK/${content.size}", first),
            Triple(206, "bytes 0-${CHUNK - 1}/${content.size + 1}", first),
            Triple(206, "bytes 0-$CHUNK/${content.size}", content.copyOf(CHUNK + 1)),
            Triple(206, null, first),
            Triple(404, null, ByteArray(0)),
            Triple(206, "bytes 0-0/${content.size}", content.copyOf(1)),
        )
        for ((code, contentRange, body) in answers) {
            mediator.instead = { exchange ->
                if (exchange.requestURI.path.endsWith(NAME)) {
                    mediator.answer(exchange, code, body, contentRange)
                    true
                } else {
                    false
                }
            }

            assertFailsWith<UpdateRejectedException>("$code $contentRange") { downloader().fetch(101) }

            assertEquals(0, part.length(), "$code $contentRange")
            assertFalse(target.exists())
        }
    }

    @Test
    fun `a file that is not the signed one is deleted`() = runTest {
        mediator.files[NAME] = content.copyOf().also { it[10] = (it[10] + 1).toByte() }

        assertFailsWith<UpdateRejectedException> { downloader().fetch(101) }

        assertFalse(part.exists())
        assertFalse(target.exists())
    }

    @Test
    fun `a busy mediator is asked again, and a try that brings nothing ends after the last pause`() = runTest {
        mediator.instead = { exchange ->
            if (exchange.requestURI.path.endsWith(NAME)) {
                exchange.sendResponseHeaders(503, -1)
                true
            } else {
                false
            }
        }

        assertFailsWith<IOException> { downloader().fetch(101) }

        assertEquals(3, ranges().size)
    }

    @Test
    fun `an answer cut after a byte time and again ends after the last pause`() = runTest {
        mediator.instead = { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            if (range != null && ranges().size <= 10) {
                val (first, last) = range.removePrefix("bytes=").split('-').map(String::toInt)
                mediator.answer(exchange, 206, content.copyOfRange(first, first + 1), "bytes $first-$last/${content.size}", declared = last - first + 1L)
                true
            } else {
                false
            }
        }

        assertFailsWith<IOException> { downloader().fetch(101) }

        assertEquals(3, ranges().size)
    }

    @Test
    fun `tries that brought nothing do not add up across the ranges that arrived`() = runTest {
        var requests = 0
        mediator.instead = { exchange ->
            if (exchange.requestURI.path.endsWith(NAME) && requests++ % 2 == 0) {
                exchange.sendResponseHeaders(503, -1)
                true
            } else {
                false
            }
        }

        assertContentEquals(content, downloader().fetch(101).readBytes())
    }

    @Test
    fun `a complete download is returned with no request`() = runTest {
        downloader().fetch(101)
        mediator.asked.clear()

        assertEquals(target, downloader().fetch(101))
        assertEquals(emptyList(), mediator.asked.toList())
    }

    @Test
    fun `at a Tor level nothing goes to the pinned client while Tor is not ready`() = runTest {
        mediator.overTor = true
        mediator.torIsReady = false

        assertFailsWith<IOException> { downloader().fetch(101) }

        assertEquals(emptyList(), mediator.asked.toList())
    }

    @Test
    fun `a level raised in the middle of a download moves the rest of it to Tor`() = runTest {
        mediator.instead = { exchange ->
            if (exchange.requestURI.path.endsWith(NAME)) mediator.overTor = true
            false
        }

        assertContentEquals(content, downloader().fetch(101).readBytes())

        assertEquals(listOf(false, false, true, true), mediator.asked.map { it.overTor })
    }

    @Test
    fun `the folder and the files are the owner's alone`() = runTest {
        if ("posix" !in folder.parentFile.toPath().fileSystem.supportedFileAttributeViews()) return@runTest

        downloader().fetch(101)

        fun mode(file: File) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath()))
        assertEquals("rwx------", mode(folder))
        assertEquals("rw-------", mode(target))
        assertEquals("rw-------", mode(File(folder, MANIFEST_NAME)))
    }

    @Test
    fun `the downloads of an earlier release make way for the next`() = runTest {
        folder.mkdirs()
        val old = File(folder, "Nyx-1.0.0-macos-arm64.zip").apply { writeText("old") }

        downloader().fetch(101)

        assertFalse(old.exists())
        assertTrue(File(folder, MANIFEST_NAME).isFile)
    }
}
