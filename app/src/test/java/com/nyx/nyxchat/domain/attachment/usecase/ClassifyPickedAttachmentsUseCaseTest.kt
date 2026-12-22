package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.attachment.AnimatedImageTypes
import com.nyx.nyxchat.domain.attachment.FeaturesLimits
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.OutgoingAttachment
import com.nyx.nyxchat.domain.attachment.model.PickedSource
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import com.nyx.nyxchat.domain.attachment.repository.PickedSourceRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The attach sheet's decision for each pick (`docs/protocols/attachments.md`, "On the device"): a still photo is an `image`,
 * an animated one a `file` marked as sent as a file, a Photo Picker pick whose bytes are something
 * else or could not be read stays an `image` for the preparer to refuse, a document is always a
 * `file`, and a pick too large to ever be sent is refused before its row exists. The
 * provider's name and size ride along for the composer's chip.
 */
class ClassifyPickedAttachmentsUseCaseTest {

    private val pickedSources: PickedSourceRepository = mock()
    private val useCase = ClassifyPickedAttachmentsUseCase(pickedSources)

    @Test
    fun `should send a still photo from the Photo Picker as an image, with its name and size`() = runTest {
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, 1_200_000, "IMG_0001.jpg"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

        assertEquals(listOf(ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "IMG_0001.jpg", 1_200_000)), classified.items)
        assertEquals(emptyList<String>(), classified.tooLarge)
    }

    @Test
    fun `should send an animated image from the Photo Picker as an animated image up to the cap and as a file above it`() = runTest {
        listOf(
            300_000L to ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "dance.gif", 300_000L, animated = true),
            AnimatedImageTypes.MAX_BYTES.toLong() to ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "dance.gif", AnimatedImageTypes.MAX_BYTES.toLong(), animated = true),
            AnimatedImageTypes.MAX_BYTES + 1L to ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.FILE, sentAsFile = true), "dance.gif", AnimatedImageTypes.MAX_BYTES + 1L),
        ).forEach { (size, expected) ->
            whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.ANIMATED_IMAGE, size, "dance.gif"))

            val classified = useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

            assertEquals("size $size", listOf(expected), classified.items)
        }
    }

    @Test
    fun `should keep a Photo Picker pick whose bytes are not a still image as an image, for the preparer to refuse`() = runTest {
        // A DNG, a BMP, a TIFF: not a format the preparer re-encodes, and never sent with its own
        // bytes either
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.OTHER, 24_000_000, "IMG_0002.dng"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

        assertEquals(listOf(ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "IMG_0002.dng", 24_000_000)), classified.items)
        assertFalse(classified.items.single().item.sentAsFile)
    }

    @Test
    fun `should keep a Photo Picker pick that could not be read as an image, so it fails closed`() = runTest {
        // A cloud item while offline, a provider that failed: the inspector saw nothing of it
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.OTHER, null, null))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

        assertEquals(listOf(ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), null, null)), classified.items)
    }

    @Test
    fun `should send every document as a file, whatever its bytes say`() = runTest {
        // A JPEG picked through the document picker stays a file, and not one "sent as a file": the user chose "Files"
        whenever(pickedSources.inspect(DOCUMENT)).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, 1_000, "scan.jpg"))
        whenever(pickedSources.inspect("$DOCUMENT/2")).thenReturn(PickedSource(PickedSourceKind.ANIMATED_IMAGE, 2_000, "loop.gif"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(DOCUMENT, "$DOCUMENT/2"), fromPhotoPicker = false))

        assertEquals(
            listOf(
                ClassifiedPick(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE), "scan.jpg", 1_000),
                ClassifiedPick(OutgoingAttachment("$DOCUMENT/2", AttachmentKind.FILE), "loop.gif", 2_000),
            ),
            classified.items,
        )
    }

    @Test
    fun `should keep the order picked across kinds`() = runTest {
        whenever(pickedSources.inspect("$PHOTO/1")).thenReturn(PickedSource(PickedSourceKind.ANIMATED_IMAGE, 10))
        whenever(pickedSources.inspect("$PHOTO/2")).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, 10))
        whenever(pickedSources.inspect("$PHOTO/3")).thenReturn(PickedSource(PickedSourceKind.OTHER, null))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf("$PHOTO/1", "$PHOTO/2", "$PHOTO/3"), fromPhotoPicker = true))

        assertEquals(listOf(AttachmentKind.IMAGE, AttachmentKind.IMAGE, AttachmentKind.IMAGE), classified.items.map { it.item.kind })
        assertEquals(listOf(true, false, false), classified.items.map { it.animated })
        assertEquals(listOf("$PHOTO/1", "$PHOTO/2", "$PHOTO/3"), classified.items.map { it.item.sourceUri })
    }

    @Test
    fun `should refuse a pick over the largest padded size and keep the rest`() = runTest {
        whenever(pickedSources.inspect(DOCUMENT)).thenReturn(PickedSource(PickedSourceKind.OTHER, FeaturesLimits.MAX_PADDED_SIZE + 1, "huge.zip"))
        whenever(pickedSources.inspect("$DOCUMENT/2")).thenReturn(PickedSource(PickedSourceKind.OTHER, FeaturesLimits.MAX_PADDED_SIZE, "fits.zip"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(DOCUMENT, "$DOCUMENT/2"), fromPhotoPicker = false))

        assertEquals(listOf(DOCUMENT), classified.tooLarge)
        assertEquals(listOf(ClassifiedPick(OutgoingAttachment("$DOCUMENT/2", AttachmentKind.FILE), "fits.zip", FeaturesLimits.MAX_PADDED_SIZE)), classified.items)
    }

    @Test
    fun `should send a video from the Photo Picker as a video, with its name and size`() = runTest {
        whenever(pickedSources.inspect(VIDEO)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 61_700_000, "PXL_20261005_143012.mp4"))
        whenever(pickedSources.isTooLongVideo(VIDEO)).thenReturn(false)

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(VIDEO), fromPhotoPicker = true))

        assertEquals(listOf(ClassifiedPick(OutgoingAttachment(VIDEO, AttachmentKind.VIDEO), "PXL_20261005_143012.mp4", 61_700_000)), classified.items)
        assertFalse(classified.items.single().item.sentAsFile)
        assertEquals(emptyList<String>(), classified.tooLong)
    }

    @Test
    fun `should refuse a Photo Picker video over 15 minutes before its row, and keep the rest`() = runTest {
        whenever(pickedSources.inspect(VIDEO)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 90_000_000, "long.mp4"))
        whenever(pickedSources.isTooLongVideo(VIDEO)).thenReturn(true)
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, 10))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(VIDEO, PHOTO), fromPhotoPicker = true))

        assertEquals(listOf(VIDEO), classified.tooLong)
        assertEquals(emptyList<String>(), classified.tooLarge)
        assertEquals(listOf(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE)), classified.items.map { it.item })
    }

    @Test
    fun `should send a Photo Picker video over the largest padded size as a video, its output being what is sent`() = runTest {
        whenever(pickedSources.inspect(VIDEO)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 1_500_000_000, "PXL_20261005_150000.mp4"))
        whenever(pickedSources.isTooLongVideo(VIDEO)).thenReturn(false)

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(VIDEO), fromPhotoPicker = true))

        assertEquals(listOf(ClassifiedPick(OutgoingAttachment(VIDEO, AttachmentKind.VIDEO), "PXL_20261005_150000.mp4", 1_500_000_000)), classified.items)
        assertEquals(emptyList<String>(), classified.tooLarge)
    }

    @Test
    fun `should tell a Photo Picker video over the largest padded size and 15 minutes as too long, not too large`() = runTest {
        whenever(pickedSources.inspect(VIDEO)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 2_000_000_000, "long.mp4"))
        whenever(pickedSources.isTooLongVideo(VIDEO)).thenReturn(true)

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(VIDEO), fromPhotoPicker = true))

        assertEquals(listOf(VIDEO), classified.tooLong)
        assertEquals(emptyList<String>(), classified.tooLarge)
        assertEquals(emptyList<ClassifiedPick>(), classified.items)
    }

    @Test
    fun `should refuse a video picked as a document over the largest padded size as too large`() = runTest {
        whenever(pickedSources.inspect(DOCUMENT)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 1_500_000_000, "clip.mp4"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(DOCUMENT), fromPhotoPicker = false))

        assertEquals(listOf(DOCUMENT), classified.tooLarge)
        verify(pickedSources, never()).isTooLongVideo(any())
    }

    @Test
    fun `should refuse a Photo Picker animated image over the largest padded size as too large`() = runTest {
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.ANIMATED_IMAGE, FeaturesLimits.MAX_PADDED_SIZE + 1))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

        assertEquals(listOf(PHOTO), classified.tooLarge)
        assertEquals(emptyList<ClassifiedPick>(), classified.items)
    }

    @Test
    fun `should send a video picked as a document as a file, without probing it`() = runTest {
        whenever(pickedSources.inspect(DOCUMENT)).thenReturn(PickedSource(PickedSourceKind.VIDEO, 1_000, "clip.mp4"))

        val classified = useCase(ClassifyPickedAttachmentsParams(listOf(DOCUMENT), fromPhotoPicker = false))

        assertEquals(listOf(OutgoingAttachment(DOCUMENT, AttachmentKind.FILE)), classified.items.map { it.item })
        verify(pickedSources, never()).isTooLongVideo(any())
    }

    @Test
    fun `should probe only the videos among Photo Picker picks`() = runTest {
        whenever(pickedSources.inspect(PHOTO)).thenReturn(PickedSource(PickedSourceKind.STILL_IMAGE, 10))

        useCase(ClassifyPickedAttachmentsParams(listOf(PHOTO), fromPhotoPicker = true))

        verify(pickedSources, never()).isTooLongVideo(any())
    }

    @Test
    fun `should skip a blank URI without asking about it`() = runTest {
        val classified = useCase(ClassifyPickedAttachmentsParams(listOf("", " "), fromPhotoPicker = true))

        assertEquals(emptyList<ClassifiedPick>(), classified.items)
        verify(pickedSources, never()).inspect(any())
    }

    @Test
    fun `should keep the name out of a pick's string form`() {
        val pick = ClassifiedPick(OutgoingAttachment(PHOTO, AttachmentKind.IMAGE), "holiday-with-grandma.jpg", 10)

        assertFalse(pick.toString().contains("grandma"))
        assertFalse(pick.toString().contains(PHOTO))
    }

    private companion object {
        const val PHOTO = "content://media/picker/0/com.android.providers.media.photopicker/media/1000012345"
        const val DOCUMENT = "content://com.android.providers.downloads.documents/document/42"
        const val VIDEO = "content://media/picker/0/com.android.providers.media.photopicker/media/1000054321"
    }
}
