package com.nyx.nyxchat.desktop.update

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.desktop.security.DesktopAppDirs
import com.nyx.nyxchat.desktop.systemName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches the signed manifest and the file it names for this system into `<data dir>/updates/`, both closed to other users of
 * the computer. The file comes in ranges, so a download that was cut goes on where it stopped. It takes its name only once it
 * has the signed size and SHA-256; until then it is a `.part`, which nothing reads but this class.
 *
 * The folder holds public release files only, and the erase of the data directory takes it along.
 */
@Singleton
class UpdateDownloader internal constructor(
    private val transport: UpdateTransport,
    private val verifier: UpdateManifestVerifier,
    private val folder: File,
    private val system: String,
    private val runningBuild: Long,
    private val now: () -> Long,
    private val retryPausesMs: List<Long> = RETRY_PAUSES_MS,
) {
    @Inject
    constructor(transport: UpdateTransport, verifier: UpdateManifestVerifier, dirs: DesktopAppDirs) : this(
        transport = transport,
        verifier = verifier,
        folder = File(dirs.root, "updates"),
        system = systemName(System.getProperty("os.name"), System.getProperty("os.arch")),
        runningBuild = BuildConfig.VERSION_CODE.toLong(),
        now = System::currentTimeMillis,
    )

    /**
     * The verified file of a build of at least [announced]. A download that is complete already is returned with no request;
     * otherwise the manifest is fetched, [onDownload] runs once it verifies, and the file is brought to its signed size.
     *
     * @throws IOException when the mediator could not be reached or did not serve what was asked
     * @throws UpdateRejectedException when what it served must not be used
     */
    suspend fun fetch(announced: Long, onDownload: () -> Unit = {}): File = withContext(Dispatchers.IO) {
        keptManifest(announced)?.file?.let { file -> File(folder, file.name).takeIf { matches(it, file) }?.let { return@withContext it } }
        try {
            val body = manifestBytes()
            val manifest = verifier.verify(body, system, runningBuild, announced, now())
            prepareFolder()
            keep(body)
            onDownload()
            download(manifest.file)
        } finally {
            transport.release()
        }
    }

    private fun keptManifest(announced: Long): UpdateManifest? {
        val kept = File(folder, MANIFEST_NAME)
        if (!kept.isFile || kept.length() > MAX_MANIFEST_BYTES) return null
        return try {
            verifier.verify(kept.readBytes(), system, runningBuild, announced, now())
        } catch (e: UpdateRejectedException) {
            null
        }
    }

    private suspend fun manifestBytes(): ByteArray = transport.get(MANIFEST_PATH) { response ->
        if (response.code != 200) throw IOException("No manifest (${response.code})")
        val body = response.body.byteStream().readNBytes(MAX_MANIFEST_BYTES + 1)
        if (body.size > MAX_MANIFEST_BYTES) throw UpdateRejectedException("the manifest is too large")
        body
    }

    private suspend fun download(file: UpdateFile): File {
        val target = File(folder, file.name)
        if (matches(target, file)) return target
        val part = File(folder, file.name + PART_SUFFIX)
        folder.listFiles().orEmpty().filter { it.name != MANIFEST_NAME && it.name != part.name }.forEach { it.delete() }
        if (part.length() > file.size) part.delete()
        createOwnerOnly(part)

        var failures = 0
        while (part.length() < file.size) {
            val have = part.length()
            try {
                val range = have..<minOf(have + CHUNK_BYTES, file.size)
                transport.get(FILES_PATH + file.name, range) { append(it, part, range, file.size) }
                failures = 0
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                // A connection cut in the middle of a range kept what had arrived. A try that brought next to nothing still counts
                failures = if (part.length() - have >= MIN_PROGRESS_BYTES) 0 else failures + 1
                if (failures > retryPausesMs.size) throw e
                if (failures > 0) delay(retryPausesMs[failures - 1])
            }
        }

        if (sha256(part) != file.sha256) {
            part.delete()
            throw UpdateRejectedException("the file is not the one the manifest names")
        }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return target
    }

    /** Appends the answer to the request for [asked] to [part], and nothing beyond it. */
    private fun append(response: Response, part: File, asked: LongRange, size: Long) {
        if (response.code == 429 || response.code >= 500) throw IOException("The mediator is busy (${response.code})")
        if (response.code != 206) throw UpdateRejectedException("the answer is not the range that was asked")
        val (first, last, total) = CONTENT_RANGE.matchEntire(response.header("Content-Range").orEmpty())?.destructured
            ?: throw UpdateRejectedException("the answer names no range")
        if (first.toLongOrNull() != asked.first || last.toLongOrNull() != asked.last || total.toLongOrNull() != size) {
            throw UpdateRejectedException("the answer is not the range that was asked")
        }

        val source = response.body.byteStream()
        FileChannel.open(part.toPath(), StandardOpenOption.WRITE, StandardOpenOption.APPEND).use { channel ->
            val buffer = ByteArray(BUFFER_BYTES)
            var left = asked.last - asked.first + 1
            while (left > 0) {
                val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (read < 0) throw IOException("The answer was cut short")
                val bytes = ByteBuffer.wrap(buffer, 0, read)
                while (bytes.hasRemaining()) channel.write(bytes)
                left -= read
            }
            if (source.read() >= 0) {
                channel.truncate(asked.first)
                throw UpdateRejectedException("the answer is longer than its range")
            }
        }
    }

    private fun matches(target: File, file: UpdateFile): Boolean = target.isFile && target.length() == file.size && sha256(target) == file.sha256

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun prepareFolder() {
        Files.createDirectories(folder.toPath())
        try {
            Files.setPosixFilePermissions(folder.toPath(), PosixFilePermissions.fromString("rwx------"))
        } catch (e: UnsupportedOperationException) {
            // Windows: the data directory's own access list is the user's
        }
    }

    private fun createOwnerOnly(file: File) {
        val ownerOnly: Array<FileAttribute<*>> = if ("posix" in file.toPath().fileSystem.supportedFileAttributeViews()) {
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            emptyArray()
        }
        try {
            Files.createFile(file.toPath(), *ownerOnly)
        } catch (e: FileAlreadyExistsException) {
            // The part of an earlier try, which goes on
        }
    }

    /** Keeps the verified manifest beside the file, for the check just before an install. */
    private fun keep(body: ByteArray) {
        val next = File(folder, MANIFEST_NAME + PART_SUFFIX)
        next.delete()
        createOwnerOnly(next)
        next.writeBytes(body)
        Files.move(next.toPath(), File(folder, MANIFEST_NAME).toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    internal companion object {
        const val MANIFEST_PATH = "/update/v1/desktop.json"
        const val FILES_PATH = "/update/v1/files/"

        /** Small enough to arrive over Tor before the onion listener cuts the connection, after 60 s. */
        const val CHUNK_BYTES = 2L * 1024 * 1024

        /** What a cut try has to bring so as not to count as failed: some 1 KB/s over the 60 s an onion connection lasts. */
        const val MIN_PROGRESS_BYTES = 64L * 1024

        private const val BUFFER_BYTES = 64 * 1024
        private val RETRY_PAUSES_MS = listOf(5_000L, 30_000L, 60_000L)
        private val CONTENT_RANGE = Regex("""bytes ([0-9]+)-([0-9]+)/([0-9]+)""")
    }
}
