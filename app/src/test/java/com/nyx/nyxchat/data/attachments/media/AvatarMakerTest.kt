package com.nyx.nyxchat.data.attachments.media

import android.graphics.BitmapFactory
import android.graphics.Color
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream

/** [AvatarMaker]: a square baseline JPEG within 256 px and 32 768 bytes, turned upright and clean of metadata. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvatarMakerTest {

    private val maker = BitmapAvatarMaker(ImageReencoder())

    @Test
    fun `should make a square baseline JPEG turned upright and free of metadata`() {
        // Given - a camera photo, wider than tall, stored sideways with a red corner at the top left
        val stored = TestImages.cameraJpeg(TestImages.cornered(600, 400, Color.BLUE, Color.RED, cornerSize = 200), TestImages.ORIENTATION_ROTATE_90)

        // When
        val jpeg = maker.make(ByteArrayInputStream(stored), stored.size.toLong())

        // Then
        assertNotNull(jpeg)
        assertTrue("${jpeg!!.size} bytes", jpeg.size <= 32_768)
        val frame = MediaSniffer.jpegFrame(jpeg)!!
        assertTrue(frame.baseline)
        assertEquals(256 to 256, frame.width to frame.height)
        assertEquals(GuardResult.Clean, ContainerMetadataGuard.checkImage(jpeg))
        // ...the corner turned clockwise to the top right, where the shown picture has it
        val shown = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertTrue(Color.red(shown.getPixel(245, 10)) > 150 && Color.blue(shown.getPixel(245, 10)) < 100)
        assertTrue(Color.blue(shown.getPixel(5, 5)) > 150)
    }

    @Test
    fun `should refuse what is not a still image`() {
        assertNull(maker.make(ByteArrayInputStream(ByteArray(64)), 64))
    }
}
