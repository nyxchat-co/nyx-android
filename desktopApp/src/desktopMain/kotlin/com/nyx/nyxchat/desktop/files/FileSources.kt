package com.nyx.nyxchat.desktop.files

import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.SourceDescription
import com.nyx.nyxchat.data.attachments.SourceGoneException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The files a picker or a drop handed the composer, named by their `file:` URI, read in place when the item is prepared,
 * and the pictures a paste or a drop staged in memory. A file needs no grant, so there is none to keep or give back, and a URI of any other
 * kind is a source that is gone. What the file is, the bytes say: the provider claims no type.
 */
@Singleton
class FileSources @Inject constructor(private val staged: StagedPhotos) : AttachmentSources {
    override fun keepGrant(uri: String): Boolean = isGranted(uri)

    override fun releaseGrant(uri: String) = Unit

    override fun isGranted(uri: String): Boolean = staged.owns(uri) && staged.size(uri) != null || fileOf(uri)?.let { it.isFile && it.canRead() } == true

    override fun describe(uri: String): SourceDescription {
        if (staged.owns(uri)) return SourceDescription(null, staged.mediaType(uri), staged.size(uri))
        val file = fileOf(uri)?.takeIf { it.isFile } ?: return SourceDescription(null, null, null)
        return SourceDescription(file.name, null, file.length())
    }

    override fun open(uri: String): InputStream {
        if (staged.owns(uri)) return staged.open(uri)
        val file = fileOf(uri) ?: throw SourceGoneException()
        return try {
            FileInputStream(file)
        } catch (e: IOException) {
            throw SourceGoneException()
        }
    }

    private fun fileOf(uri: String): File? = try {
        URI(uri).takeIf { it.scheme == "file" }?.let { File(it) }
    } catch (e: URISyntaxException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
