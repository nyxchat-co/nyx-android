package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.data.attachments.SourceGoneException
import com.nyx.nyxchat.domain.attachment.repository.CapturedPhotoRepository
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The pictures that came in as bytes, a paste or a drag from another app, held in memory under a `nyx-capture://` name
 * until the composer takes or drops them. They never touch a disk, and a camera never makes one here.
 */
@Singleton
class StagedPhotos @Inject constructor() : CapturedPhotoRepository {
    private val lock = Any()
    private val staged = HashMap<String, Staged>()

    private class Staged(val bytes: ByteArray, val mediaType: String?)

    override suspend fun keep(jpeg: ByteArray, rotationDegrees: Int): String? = null

    override fun stage(bytes: ByteArray, mediaType: String?): String {
        val uri = SCHEME + UUID.randomUUID()
        synchronized(lock) { staged[uri] = Staged(bytes, mediaType) }
        return uri
    }

    override fun discard(sourceUri: String) {
        synchronized(lock) { staged.remove(sourceUri) }?.bytes?.fill(0)
    }

    fun owns(sourceUri: String): Boolean = sourceUri.startsWith(SCHEME)

    fun size(sourceUri: String): Long? = synchronized(lock) { staged[sourceUri]?.bytes?.size?.toLong() }

    fun mediaType(sourceUri: String): String? = synchronized(lock) { staged[sourceUri]?.mediaType }

    fun open(sourceUri: String): InputStream {
        val found = synchronized(lock) { staged[sourceUri] } ?: throw SourceGoneException()
        return ByteArrayInputStream(found.bytes)
    }

    private companion object {
        const val SCHEME = "nyx-capture://"
    }
}
