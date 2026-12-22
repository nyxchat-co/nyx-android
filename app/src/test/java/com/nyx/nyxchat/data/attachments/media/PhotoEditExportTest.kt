package com.nyx.nyxchat.data.attachments.media

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.domain.attachment.editor.PhotoEdits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the media editor writes (`docs/protocols/attachments.md`): a camera JPEG that carried EXIF, GPS and a
 * thumbnail comes out of an edit as a JPEG with none of them, so the metadata stays stripped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoEditExportTest {

    @Test
    fun `should export an edited camera photo with no EXIF`() {
        // Given - a camera JPEG with its metadata, decoded and drawn on
        val camera = TestImages.cameraJpeg(TestImages.gradient(64, 48), orientation = 6)
        assertTrue(contains(camera, "Exif"))
        val bitmap = PhotoEdits.copyOf(BitmapFactory.decodeByteArray(camera, 0, camera.size))
        PhotoEdits.stroke(bitmap, 4f, 4f, 40f, 30f, 6f, Color.RED)
        val blurred = PhotoEdits.rotateClockwise(bitmap)
        PhotoEdits.blur(blurred, 20f, 20f, 30f, 30f, 24f)

        // When
        val exported = CapturedPhotos.encode(blurred)!!

        // Then - a JPEG of the edited size, with no Exif, XMP, comment or thumbnail
        assertEquals(SniffedType.JPEG, MediaSniffer.sniff(exported))
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(exported))
        assertFalse(contains(exported, "Exif"))
        assertFalse(contains(exported, "xmp"))
        val decoded = BitmapFactory.decodeByteArray(exported, 0, exported.size)
        assertEquals(48 to 64, decoded.width to decoded.height)
    }

    @Test
    fun `should turn a picture as its EXIF orientation says, as API 26 and 27 need`() {
        // orientation, expected width x height of a 64 x 48 picture, and where its red top left corner lands
        val rows = listOf(
            Triple(ExifInterface.ORIENTATION_NORMAL, 64 to 48, 0 to 0),
            Triple(ExifInterface.ORIENTATION_ROTATE_90, 48 to 64, 47 to 0),
            Triple(ExifInterface.ORIENTATION_ROTATE_180, 64 to 48, 63 to 47),
            Triple(ExifInterface.ORIENTATION_ROTATE_270, 48 to 64, 0 to 63),
            Triple(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, 64 to 48, 63 to 0),
        )
        rows.forEach { (orientation, size, corner) ->
            val shown = PhotoEdits.oriented(TestImages.cornered(64, 48, Color.BLUE, Color.RED, cornerSize = 8), orientation)
            assertEquals("$orientation", size, shown.width to shown.height)
            assertEquals("$orientation", Color.RED, shown.getPixel(corner.first, corner.second))
        }
    }

    private fun contains(bytes: ByteArray, text: String): Boolean = String(bytes, Charsets.ISO_8859_1).contains(text)
}
