package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.di.DirectoryCacheDir
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The last verified directory as it came back off disk, together with what is needed to
 * revalidate it and to throttle the next attempt.
 */
data class CachedDirectory(
    val document: VerifiedDirectoryDocument,
    val etag: String?,
    val fetchedAt: Long,
)

/**
 * Persists the last verified directory document so the list renders offline
 * (`docs/protocols/whistles.md`, "Signed directory").
 *
 * Two rules make this safe to read back:
 *
 * - **The signature is checked again on load.** The cache is a file in app storage, not a trust
 *   boundary. A document that was verified before going in still has to verify coming out, so a
 *   tampered or truncated file is discarded instead of rendered.
 * - **Writes are atomic.** Bytes go to a temporary file and are renamed into place, so a process
 *   death mid-write leaves the previous good document rather than half of a new one.
 *
 * Only the signed bytes and the `ETag` are stored. Nothing here says which entry the user looked
 * at or opened — the file is identical on every device that fetched the same directory.
 */
@Singleton
class OrgDirectoryCache @Inject constructor(
    @DirectoryCacheDir private val cacheDir: File,
    private val verifier: SignedDirectoryVerifier,
    private val originConfig: MediatorOriginConfig,
) {

    /**
     * The cached document, or null when there is none, it cannot be read, or it no longer
     * verifies.
     *
     * A document that fails verification here is deleted: keeping it would mean re-checking a
     * known-bad file on every launch, and there is nothing to salvage from it.
     */
    suspend fun load(): CachedDirectory? = withContext(Dispatchers.IO) {
        // No origin means no way to resolve the logo URLs the document carries, so there is
        // nothing that can be verified into a usable directory.
        val mediatorOrigin = originConfig.origin ?: return@withContext null

        val documentFile = File(cacheDir, FILE_DOCUMENT)
        if (!documentFile.isFile) return@withContext null

        try {
            val bytes = documentFile.readBytes()
            // minVersion 0: this *is* the highest version this device has verified, so it has
            // nothing to be a rollback of. Rollback protection applies to what arrives next.
            // No freshAt: threads that are already open read the organisation's DID from this
            // document, so it has to load after its expiry too.
            val document = verifier.verify(bytes, mediatorOrigin, minVersion = 0L, freshAt = null)
            val meta = readMeta()
            CachedDirectory(
                document = document,
                etag = meta?.optString(FIELD_ETAG)?.takeIf { it.isNotEmpty() },
                fetchedAt = meta?.optLong(FIELD_FETCHED_AT, 0L) ?: 0L,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: DirectoryRejectedException) {
            Logger.security(TAG, "Cached directory no longer verifies, discarding it: ${e.message}")
            clear()
            null
        } catch (e: IOException) {
            Logger.w(TAG, "Could not read the cached directory: ${Logger.describeThrowable(e)}")
            null
        }
    }

    /**
     * Replaces the cached document with [document].
     *
     * Best effort: a cache that cannot be written costs an extra fetch next launch, which is not
     * worth failing a refresh the user already got a good answer from.
     */
    suspend fun store(document: VerifiedDirectoryDocument, etag: String?, fetchedAt: Long) {
        withContext(Dispatchers.IO) {
            try {
                if (!cacheDir.isDirectory && !cacheDir.mkdirs()) {
                    Logger.w(TAG, "Could not create the directory cache folder")
                    return@withContext
                }

                writeAtomically(FILE_DOCUMENT, document.rawBytes)

                val meta = JSONObject().apply {
                    put(FIELD_ETAG, etag.orEmpty())
                    put(FIELD_FETCHED_AT, fetchedAt)
                }
                writeAtomically(FILE_META, meta.toString().toByteArray(Charsets.UTF_8))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Logger.w(TAG, "Could not write the directory cache: ${Logger.describeThrowable(e)}")
            }
        }
    }

    /** Removes the cached document and its metadata. */
    suspend fun clear() {
        withContext(Dispatchers.IO) {
            File(cacheDir, FILE_DOCUMENT).delete()
            File(cacheDir, FILE_META).delete()
        }
    }

    /**
     * Writes [bytes] to [name] through a temporary file so a reader never sees a partial document.
     *
     * `File.renameTo` within one directory is a rename(2) on Android's filesystems, which is
     * atomic — the reader sees either the old file or the whole new one.
     */
    private fun writeAtomically(name: String, bytes: ByteArray) {
        val target = File(cacheDir, name)
        val temporary = File(cacheDir, "$name$SUFFIX_TEMPORARY")

        temporary.writeBytes(bytes)
        if (!temporary.renameTo(target)) {
            // Some filesystems refuse to rename onto an existing file; clear the way and retry
            // once. A failure after that leaves the previous document intact.
            target.delete()
            if (!temporary.renameTo(target)) {
                temporary.delete()
                throw IOException("Could not replace $name")
            }
        }
    }

    private fun readMeta(): JSONObject? = try {
        val metaFile = File(cacheDir, FILE_META)
        if (metaFile.isFile) JSONObject(metaFile.readText(Charsets.UTF_8)) else null
    } catch (e: IOException) {
        null
    } catch (e: org.json.JSONException) {
        null
    }

    private companion object {
        const val TAG = "OrgDirectoryCache"
        const val FILE_DOCUMENT = "directory.json"
        const val FILE_META = "directory.meta.json"
        const val SUFFIX_TEMPORARY = ".tmp"
        const val FIELD_ETAG = "etag"
        const val FIELD_FETCHED_AT = "fetched_at"
    }
}
