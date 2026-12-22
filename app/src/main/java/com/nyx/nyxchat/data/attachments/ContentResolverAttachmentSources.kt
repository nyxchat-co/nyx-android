package com.nyx.nyxchat.data.attachments

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Process
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/** [AttachmentSources] over the app's `ContentResolver`. */
@Singleton
class ContentResolverAttachmentSources @Inject constructor(
    @ApplicationContext private val context: Context,
) : AttachmentSources {

    override fun keepGrant(uri: String): Boolean = try {
        context.contentResolver.takePersistableUriPermission(uri.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (e: SecurityException) {
        // The provider offers no lasting grant: a GET_CONTENT pick, held for this process only
        false
    }

    override fun releaseGrant(uri: String) {
        val parsed = uri.toUri()
        if (context.contentResolver.persistedUriPermissions.none { it.uri == parsed }) return
        try {
            context.contentResolver.releasePersistableUriPermission(parsed, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Already given back
        }
    }

    override fun isGranted(uri: String): Boolean {
        val parsed = uri.toUri()
        if (context.contentResolver.persistedUriPermissions.any { it.uri == parsed && it.isReadPermission }) return true
        return context.checkUriPermission(parsed, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }

    override fun describe(uri: String): SourceDescription {
        val parsed = uri.toUri()
        val resolver = context.contentResolver
        val mediaType = try {
            resolver.getType(parsed)
        } catch (e: RuntimeException) {
            null
        }
        return try {
            resolver.query(parsed, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                SourceDescription(
                    displayName = if (nameColumn >= 0 && !cursor.isNull(nameColumn)) cursor.getString(nameColumn) else null,
                    mediaType = mediaType,
                    size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn).takeIf { it >= 0 } else null,
                )
            }
        } catch (e: RuntimeException) {
            null
        } ?: SourceDescription(displayName = null, mediaType = mediaType, size = null)
    }

    override fun shownSize(uri: String, kind: AttachmentKind): Pair<Int, Int>? = when (kind) {
        AttachmentKind.IMAGE -> imageSize(uri)
        AttachmentKind.VIDEO -> videoSize(uri)
        AttachmentKind.VOICE, AttachmentKind.FILE -> null
    }?.takeIf { (width, height) -> width > 0 && height > 0 }

    private fun imageSize(uri: String): Pair<Int, Int>? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        val orientation = open(uri).use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        val turned = orientation in TURNED_ORIENTATIONS
        if (turned) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun videoSize(uri: String): Pair<Int, Int>? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri.toUri())
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (width == null || height == null) {
                null
            } else if (rotation % HALF_TURN == QUARTER_TURN) {
                height to width
            } else {
                width to height
            }
        } catch (e: RuntimeException) {
            null
        } finally {
            retriever.release()
        }
    }

    override fun open(uri: String): InputStream = try {
        context.contentResolver.openInputStream(uri.toUri()) ?: throw SourceGoneException()
    } catch (e: SecurityException) {
        throw SourceGoneException()
    } catch (e: FileNotFoundException) {
        throw SourceGoneException()
    }
}

/** The EXIF orientations that swap a picture's width and height when it is shown. */
private val TURNED_ORIENTATIONS = setOf(
    ExifInterface.ORIENTATION_ROTATE_90,
    ExifInterface.ORIENTATION_ROTATE_270,
    ExifInterface.ORIENTATION_TRANSPOSE,
    ExifInterface.ORIENTATION_TRANSVERSE,
)

private const val HALF_TURN = 180
private const val QUARTER_TURN = 90
