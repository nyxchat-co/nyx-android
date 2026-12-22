package com.nyx.nyxchat.data.attachments.export

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `cacheDir/export/`, the one place where an attachment's plaintext rests in a file
 * (`docs/protocols/attachments.md`, "On the device"): the copies "Open with" and "Share" decrypt for another app,
 * which [ExportFileProvider] serves and nothing else does.
 *
 * - **Names.** A copy is named by a readable share name in a folder named by a random id
 *   ([newFile]); one without a share name by a random id and an extension from its claimed type.
 *   Never by a contact, a conversation or an id of the item.
 * - **Ten minutes at most.** A copy handed out ([track]) is deleted [TTL_MS] after it was handed
 *   out, or when the other app returns ([remove]), whichever comes first. Its age is on
 *   elapsedRealtime, which counts through deep sleep. Its timer waits with `delay`, whose clock
 *   stops while the device sleeps, so it reads elapsedRealtime again at least every
 *   [AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS], and a copy goes within that much awake
 *   time once the device wakes past its 10 minutes. Until then the provider already refuses it
 *   ([isServable]).
 * - **This process's copies only.** The provider serves a copy only while this process tracks it
 *   and it is within its 10 minutes ([isServable]). What an earlier process left has no timer
 *   here: [emptyAtStart] deletes it when the provider is created, at the start of every process,
 *   and [expire] deletes whatever is left by its write time, before every new copy and whenever
 *   another app returns.
 * - **The lock and the PIN.** [sweep] deletes everything here, at the app lock before the lock's
 *   cleanup first suspends, and [empty] after each PIN and at a logout.
 *
 * Building it touches no file and opens no key.
 */
@Singleton
class ExportDirectory internal constructor(
    private val cacheDir: () -> File,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val elapsedRealtime: () -> Long,
) : ExportSweeper {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        cacheDir = { context.cacheDir },
        scope = CoroutineScope(SupervisorJob() + ioDispatcher),
        ioDispatcher = ioDispatcher,
        // A file's write time is on the wall clock
        clock = System::currentTimeMillis,
        // A copy's age, which the user cannot wind back and which counts through deep sleep
        elapsedRealtime = SystemClock::elapsedRealtime,
    )

    private val directory: File by lazy { File(cacheDir(), DIRECTORY) }

    /** The copies handed out and not yet deleted, by the URI each was handed out under. */
    private val exports = ConcurrentHashMap<String, Export>()

    /** A copy handed out at [handedOutAt], on elapsedRealtime. */
    private class Export(val file: File, val handedOutAt: Long, val timer: Job)

    /**
     * A new, empty file here, named by a random id and [extension]; named [name], in a folder of
     * its own named by a random id, when one is given (the other app shows it).
     */
    fun newFile(extension: String?, name: String? = null): File {
        directory.mkdirs()
        if (name != null) {
            val folder = File(directory, UUID.randomUUID().toString()).also { it.mkdirs() }
            return File(folder, name).also { it.createNewFile() }
        }
        val name = UUID.randomUUID().toString() + extension?.let { ".$it" }.orEmpty()
        return File(directory, name).also { it.createNewFile() }
    }

    /** Deletes [file] and the folder of its own it sits in, if it has one. */
    fun discard(file: File) {
        file.delete()
        file.parentFile?.takeIf { it != directory }?.delete()
    }

    /** [file], written in full, is handed out as [uri]: its 10 minutes start now. */
    fun track(file: File, uri: Uri) {
        val key = uri.toString()
        val handedOutAt = elapsedRealtime()
        val timer = scope.launch {
            while (true) {
                val left = timeLeft(handedOutAt)
                if (left == 0L) break
                delay(minOf(left, AppConstants.Security.APP_LOCK_DEADLINE_RECHECK_MS))
            }
            forget(key)?.file?.let(::discard)
        }
        exports.put(key, Export(file, handedOutAt, timer))?.let { replaced ->
            replaced.timer.cancel()
            if (replaced.file != file) discard(replaced.file)
        }
    }

    /**
     * Whether [uri] names a copy this process handed out and has not deleted, within its 10
     * minutes: the provider serves nothing else. A copy past them is deleted here, before its
     * timer gets to it.
     */
    fun isServable(uri: Uri): Boolean {
        val key = uri.toString()
        val export = exports[key] ?: return false
        if (timeLeft(export.handedOutAt) > 0L) return true
        if (exports.remove(key, export)) {
            export.timer.cancel()
            discard(export.file)
        }
        return false
    }

    /**
     * The other app returned from [uri]: its copy is deleted, and its timer stopped.
     *
     * @return whether [uri] named a copy handed out here and not deleted yet
     */
    fun remove(uri: Uri): Boolean {
        val export = forget(uri.toString()) ?: return false
        discard(export.file)
        return true
    }

    /**
     * Deletes every copy handed out [TTL_MS] ago or longer, and every file here written that long
     * ago by its write time, such as one an earlier process left that [emptyAtStart] could not
     * delete.
     */
    fun expire() {
        exports.entries.filter { timeLeft(it.value.handedOutAt) == 0L }.forEach { forget(it.key)?.file?.let(::discard) }
        val cutoff = clock() - TTL_MS
        val expired = directory.listFiles().orEmpty().filter { it.lastModified() <= cutoff }
        if (expired.isEmpty()) return
        exports.entries.filter { it.value.file in expired }.forEach { forget(it.key) }
        expired.forEach { it.deleteRecursively() }
    }

    /** Deletes everything here and stops every timer, at once, on the caller's thread. */
    fun sweep() {
        exports.keys.toList().forEach { forget(it) }
        deleteContents(directory)
    }

    /** [sweep], on the I/O dispatcher. */
    override suspend fun empty() {
        withContext(ioDispatcher) { sweep() }
    }

    private fun timeLeft(handedOutAt: Long): Long = (handedOutAt + TTL_MS - elapsedRealtime()).coerceAtLeast(0L)

    private fun forget(key: String): Export? = exports.remove(key)?.also { it.timer.cancel() }

    companion object {
        /** How long a copy lives at most. */
        const val TTL_MS = 10 * 60_000L

        private const val DIRECTORY = "export"

        /**
         * Deletes everything in `export/` under [cacheDir], at the start of a process, before it
         * hands out or serves any copy ([ExportFileProvider.onCreate]): no timer of the new
         * process tracks what an earlier one left there. It builds nothing and reads no key.
         */
        fun emptyAtStart(cacheDir: File) {
            deleteContents(File(cacheDir, DIRECTORY))
        }

        private fun deleteContents(directory: File) {
            directory.listFiles()?.forEach { it.deleteRecursively() }
        }
    }
}
