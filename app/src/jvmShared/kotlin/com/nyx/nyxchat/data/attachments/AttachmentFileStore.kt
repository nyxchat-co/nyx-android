package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.local.database.dao.AttachmentDao
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.di.IoDispatcher
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where attachment files live on the device, and the sweep that deletes the ones nothing owns
 * (`docs/protocols/attachments.md`, "On the device").
 *
 * - `noBackupFilesDir/attachments/<local uuid>.nyxb`: the ciphertext of an item, exactly as it
 *   goes on the wire, named by a random local id and never by the blob id. A download in progress
 *   is `<name>.part` until it is verified. The item's `attachments` row names the file in
 *   `local_file`; an item encrypted again from this device's own copy of another names
 *   that copy in `source_uri` until it is encrypted ([isLocalFileName]).
 * - `noBackupFilesDir/tmp/`: plaintext of a voice note or a video while it is being recorded or
 *   prepared ([newTmpFile]): the in-app camera's raw recording until its item is encrypted, and a
 *   transcoder's output until it is encrypted. It is emptied at every start ([emptyTmpAtStart]), at the app lock and
 *   at a logout ([emptyTmp]), never by the sweep.
 *
 * `noBackupFilesDir` is outside Auto Backup. The database is reached through [Lazy], so building
 * this class opens neither SQLCipher nor anything else; only the sweep reads it.
 *
 * A writer names its file in the row before it creates the file, or, for a file no row names yet
 * (a voice draft), holds its name in memory ([hold]) before it creates the file and until a row
 * names it. So the sweep never mistakes a file of a live item or of a draft for an orphan.
 */
@Singleton
class AttachmentFileStore internal constructor(
    private val referencedFileNames: suspend () -> List<String>,
    private val ioDispatcher: CoroutineDispatcher,
    noBackupDir: () -> File,
) {

    @Inject
    constructor(
        dirs: AppDirs,
        attachmentDao: Lazy<AttachmentDao>,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        referencedFileNames = { attachmentDao.get().getLocalFileNames() },
        ioDispatcher = ioDispatcher,
        noBackupDir = { dirs.noBackupFiles },
    )

    private val attachmentsDir: File by lazy { File(noBackupDir(), ATTACHMENTS_DIRECTORY) }
    private val tmpDir: File by lazy { File(noBackupDir(), TMP_DIRECTORY) }

    /** Set by the first sweep of this process; see [sweepOrphanedFiles]. */
    private val swept = AtomicBoolean(false)

    /** The names under `attachments/` the sweep leaves alone though no row names them; see [hold]. */
    private val held: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Guards [tmpEmptiedAtStart]. */
    private val tmpStart = Any()

    /** Whether this process has emptied `tmp/` once; see [emptyTmpAtStart]. */
    private var tmpEmptiedAtStart = false

    /** A fresh file name for a new item's ciphertext. */
    fun newLocalFileName(): String = "${UUID.randomUUID()}$CIPHERTEXT_EXTENSION"

    /**
     * A fresh file under `tmp/`, for the plaintext of a voice note being recorded, or of a
     * video being transcoded ([newTmpVideoFile]); `tmp/` is created when it is missing. Every writer
     * of `tmp/` takes its file from here. The first call of a process empties `tmp/` first, unless
     * [emptyTmpAtStart] did already, so that emptying never deletes a file of this process. Called
     * off the main thread: it touches the disk.
     */
    fun newTmpFile(): File = newTmp(VOICE_EXTENSION)

    /**
     * A fresh file under `tmp/` for a video being recorded by the in-app camera ([CameraVideos]) or
     * transcoded, as [newTmpFile] makes one.
     */
    fun newTmpVideoFile(): File = newTmp(VIDEO_EXTENSION)

    private fun newTmp(extension: String): File {
        emptyTmpOnce()
        return File(tmpDir.apply { mkdirs() }, "${UUID.randomUUID()}$extension")
    }

    /**
     * Keeps the sweep away from [localFile], a name under `attachments/` that no row names yet:
     * a voice draft's. The writer holds the name before it creates the file and
     * [release]s it once a row names the file, or once the file is gone. A hold lives in memory
     * only, so it ends with the process, and the app lock, which discards every draft, ends each
     * one.
     */
    fun hold(localFile: String) {
        held += localFile
    }

    /** Ends the [hold] on [localFile]: a row names the file now, or it is gone. */
    fun release(localFile: String) {
        held -= localFile
    }

    /**
     * The file [localFile] names under `noBackupFilesDir/attachments`.
     *
     * @throws IllegalArgumentException for a name that is not a single path segment.
     */
    fun fileFor(localFile: String): File {
        require(isSingleSegment(localFile)) { "Not a local attachment file name" }
        return File(attachmentsDir, localFile)
    }

    /**
     * The `.part` of [localFile]: a download in progress, until it is verified and renamed to
     * [fileFor].
     *
     * @throws IllegalArgumentException for a name that is not a single path segment.
     */
    fun partialFileFor(localFile: String): File = File(fileFor(localFile).path + PARTIAL_EXTENSION)

    /** Whether the file [localFile] names under `attachments/` is there; a name that is not a single path segment names none. */
    suspend fun exists(localFile: String): Boolean {
        if (!isSingleSegment(localFile)) return false
        return withContext(ioDispatcher) { File(attachmentsDir, localFile).isFile }
    }

    /**
     * Empties `tmp/`, the plaintext of preparations in progress, as the app lock does. It
     * reads no row.
     */
    suspend fun emptyTmp() {
        withContext(ioDispatcher) { deleteTmpContents() }
    }

    /**
     * Empties `tmp/` at the start of a process: the plaintext a crash, a
     * kill or a dead battery left of a recording or a preparation. It reads no row and opens no
     * key, so the Application calls it before any PIN. It empties `tmp/` once per process, and not
     * at all once [newTmpFile] did, so a file this process is writing never goes.
     */
    suspend fun emptyTmpAtStart() {
        withContext(ioDispatcher) { emptyTmpOnce() }
    }

    private fun emptyTmpOnce() {
        synchronized(tmpStart) {
            if (tmpEmptiedAtStart) return
            tmpEmptiedAtStart = true
            deleteTmpContents()
        }
    }

    private fun deleteTmpContents() {
        tmpDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /**
     * Deletes the files [localFiles] name under `attachments/`, and their `.part`, after the rows
     * that named them are gone. A name that is not a single path segment is skipped.
     */
    suspend fun deleteFiles(localFiles: Collection<String>) {
        if (localFiles.isEmpty()) return
        withContext(ioDispatcher) {
            for (name in localFiles) {
                val file = try {
                    fileFor(name)
                } catch (e: IllegalArgumentException) {
                    continue
                }
                file.delete()
                File(file.path + PARTIAL_EXTENSION).delete()
            }
        }
    }

    /**
     * Copies the finished file [localFile] names to a new file under a fresh name, and returns the
     * new name; null when [localFile] is not there, is not a single path segment or cannot be read
     * or written, in which case no file is left. The copy is [hold]en: the caller [release]s it
     * once a row names it, or deletes it ([deleteFiles]) when none will. A message forwarded takes
     * a copy of each item's ciphertext this way, because encrypting an item again deletes the file
     * it reads and the original belongs to the message it came from.
     */
    suspend fun copyOf(localFile: String): String? {
        if (!isSingleSegment(localFile)) return null
        val name = newLocalFileName()
        hold(name)
        val copied = withContext(ioDispatcher) {
            val source = File(attachmentsDir, localFile)
            val target = File(attachmentsDir, name)
            try {
                source.isFile && source.copyTo(target).isFile
            } catch (e: IOException) {
                target.delete()
                false
            }
        }
        if (!copied) release(name)
        return name.takeIf { copied }
    }

    /** The bytes of every file under `attachments/`, finished or `.part`, as they are on disk. */
    suspend fun attachmentsBytes(): Long = withContext(ioDispatcher) { attachmentsDir.listFiles().orEmpty().sumOf { if (it.isFile) it.length() else 0L } }

    /** The bytes under `tmp/`, the plaintext of preparations in progress. */
    suspend fun tmpBytes(): Long = withContext(ioDispatcher) { tmpDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /**
     * The bytes the file [localFile] names holds on disk, and its `.part`; 0 for a file that is
     * not there and for a name that is not a single path segment.
     */
    suspend fun sizeOf(localFile: String): Long {
        if (!isSingleSegment(localFile)) return 0L
        return withContext(ioDispatcher) {
            val file = File(attachmentsDir, localFile)
            (if (file.isFile) file.length() else 0L) + File(file.path + PARTIAL_EXTENSION).let { if (it.isFile) it.length() else 0L }
        }
    }

    /**
     * Deletes every file under `attachments/` whose name, or whose name without `.part`, no row
     * references and no [hold] keeps. Such a file is ciphertext whose key is gone: left by a crash,
     * a voice draft of a process that died (its key lived in memory only), or a downgrade that
     * recreated the database.
     *
     * The transfer layer calls it after each PIN, once the session is usable; it reads the
     * database. The first call in a process sweeps, and so do the first call after a sweep that
     * threw or was cancelled and the first after [armNextSweep]; every other call returns 0 at
     * once, because by then a preparation of this process can own a file no row names yet.
     *
     * `tmp/` is left alone: the PIN's sweep runs once Navia is open, by when a voice note can be
     * being recorded into `tmp/`. The start and the app lock empty it instead.
     *
     * The files are listed, then the holds are read, then the rows: a file listed is either still
     * held when the holds are read, or named by a row stored before its hold ended. The rows are
     * read before anything is deleted, so a failed read deletes nothing and lets the next call sweep
     * again. With no attachment file at all, the database is not read.
     *
     * @return how many files it deleted
     */
    suspend fun sweepOrphanedFiles(): Int {
        if (!swept.compareAndSet(false, true)) return 0
        try {
            return withContext(ioDispatcher) {
                val files = attachmentsDir.listFiles().orEmpty()
                if (files.isEmpty()) return@withContext 0

                val kept = HashSet(held)
                kept += referencedFileNames()
                files.count { file -> file.name.removeSuffix(PARTIAL_EXTENSION) !in kept && file.deleteRecursively() }
            }
        } catch (e: Throwable) {
            swept.set(false)
            throw e
        }
    }

    /**
     * Lets the next [sweepOrphanedFiles] sweep, whether or not this process swept already. It
     * reads no row and touches no file. The app lock calls it, once the transfers and the
     * preparations have stopped and the voice drafts are discarded: from then on every file no row
     * names is an orphan, and the next PIN's sweep, once the session is usable, deletes it.
     */
    fun armNextSweep() {
        swept.set(false)
    }

    companion object {
        private const val ATTACHMENTS_DIRECTORY = "attachments"
        private const val TMP_DIRECTORY = "tmp"
        private const val CIPHERTEXT_EXTENSION = ".nyxb"
        private const val PARTIAL_EXTENSION = ".part"
        private const val VOICE_EXTENSION = ".m4a"
        private const val VIDEO_EXTENSION = ".mp4"

        /**
         * Whether [source], an item's `source_uri`, names a file under `attachments/` rather than
         * a picked URI: this device's own copy of an item, which an item of a message sent again
         * past its replay window is encrypted again from. A file name has no scheme, so no
         * `:`, and is a single path segment; `AttachmentDao` tells them apart by the `:` as well.
         */
        fun isLocalFileName(source: String): Boolean = ':' !in source && isSingleSegment(source)

        private fun isSingleSegment(name: String): Boolean = name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name
    }
}
