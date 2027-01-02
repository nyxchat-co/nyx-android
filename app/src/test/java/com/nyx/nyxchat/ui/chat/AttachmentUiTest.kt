package com.nyx.nyxchat.ui.chat

import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentImageRef
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.chat.components.AttachmentBubbleDefaults
import com.nyx.nyxchat.ui.chat.components.waveformBarsFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mapping behind every attachment tile (`docs/protocols/attachments.md`, "On the device"): which actions each
 * state of each kind offers on each side, what the tile says, which images it asks Coil for, and
 * the shape, waveform and progress it draws. The tile itself only draws what is decided here, so
 * this is where a wrong button or a wrong line would come from.
 */
class AttachmentUiTest {

    // Receiver: image

    @Test
    fun `a remote image offers Download with its blurred thumbnail and no content`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.REMOTE).received()

        assertEquals(setOf(AttachmentAction.DOWNLOAD), ui.actions)
        assertEquals(AttachmentImageRef.preview(ITEM), ui.previewRef)
        assertNull(ui.contentRef)
        assertNull(ui.status)
        assertNull(ui.progress)
    }

    @Test
    fun `a downloading image shows its progress and the stop on its ring`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.DOWNLOADING, transferredBytes = 250).received()

        assertEquals(setOf(AttachmentAction.CANCEL_DOWNLOAD), ui.actions)
        assertEquals(0.25f, ui.progress!!, 0.001f)
        assertEquals(AttachmentStatus.DOWNLOADING, ui.status)
        assertNull(ui.contentRef)
    }

    @Test
    fun `an available image opens the viewer and asks Coil for the content`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).received()

        assertEquals(setOf(AttachmentAction.OPEN), ui.actions)
        assertEquals(AttachmentImageRef.item(ITEM), ui.contentRef)
        assertEquals(AttachmentImageRef.preview(ITEM), ui.previewRef)
        assertNull(ui.status)
    }

    @Test
    fun `an expired or removed image says it is no longer available and offers nothing`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.EXPIRED).received()

        assertEquals(AttachmentStatus.UNAVAILABLE, ui.status)
        assertEquals(emptySet<AttachmentAction>(), ui.actions)
        assertNull(ui.contentRef)
    }

    @Test
    fun `a corrupt image says it is damaged and offers nothing`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.CORRUPT).received()

        assertEquals(AttachmentStatus.CORRUPT, ui.status)
        assertEquals(emptySet<AttachmentAction>(), ui.actions)
    }

    @Test
    fun `a refused item says it could not be opened and offers nothing`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.REFUSED).received()

        assertEquals(AttachmentStatus.UNOPENABLE, ui.status)
        assertEquals(emptySet<AttachmentAction>(), ui.actions)
    }

    // Receiver: video

    @Test
    fun `a remote video offers Download under its poster`() {
        val ui = attachment(AttachmentKind.VIDEO, TransferState.REMOTE, mediaType = MP4).received()

        assertEquals(setOf(AttachmentAction.DOWNLOAD), ui.actions)
        assertEquals(AttachmentImageRef.preview(ITEM), ui.previewRef)
        assertNull(ui.contentRef)
    }

    @Test
    fun `a downloading video can be opened and played progressively, or stopped`() {
        val ui = attachment(AttachmentKind.VIDEO, TransferState.DOWNLOADING, mediaType = MP4, transferredBytes = 500).received()

        assertEquals(setOf(AttachmentAction.OPEN, AttachmentAction.CANCEL_DOWNLOAD), ui.actions)
        assertEquals(0.5f, ui.progress!!, 0.001f)
    }

    @Test
    fun `an available video opens the viewer and never asks Coil for content`() {
        val ui = attachment(AttachmentKind.VIDEO, TransferState.AVAILABLE, mediaType = MP4).received()

        assertEquals(setOf(AttachmentAction.OPEN), ui.actions)
        assertNull("a video has no still to decode", ui.contentRef)
        assertEquals(AttachmentImageRef.preview(ITEM), ui.previewRef)
    }

    // Receiver: voice

    @Test
    fun `a remote voice note offers Download and no picture`() {
        val ui = attachment(AttachmentKind.VOICE, TransferState.REMOTE, mediaType = M4A).received()

        assertEquals(setOf(AttachmentAction.DOWNLOAD), ui.actions)
        assertNull(ui.previewRef)
        assertNull(ui.contentRef)
    }

    @Test
    fun `a downloading voice note waits to be whole before it plays, and can be stopped`() {
        val ui = attachment(AttachmentKind.VOICE, TransferState.DOWNLOADING, mediaType = M4A, transferredBytes = 100).received()

        assertEquals(setOf(AttachmentAction.CANCEL_DOWNLOAD), ui.actions)
        assertEquals(0.1f, ui.progress!!, 0.001f)
    }

    @Test
    fun `an available voice note plays in place`() {
        val ui = attachment(AttachmentKind.VOICE, TransferState.AVAILABLE, mediaType = M4A, durationMs = 7_400).received()

        assertEquals(setOf(AttachmentAction.PLAY), ui.actions)
        assertEquals(7_400L, ui.durationMs)
    }

    @Test
    fun `a voice note carries its waveform fitted to the tile's bars`() {
        val ui = attachment(AttachmentKind.VOICE, TransferState.AVAILABLE, mediaType = M4A, waveform = (0..99).toList()).received()

        val bars = ui.waveform!!
        assertEquals(WAVEFORM_BARS, bars.size)
        assertEquals("the loudest of the first bucket", 1, bars.first())
        assertEquals("the loudest of the last bucket", 99, bars.last())
    }

    @Test
    fun `a voice note that came with no waveform carries none, and only a voice note carries one`() {
        assertNull(attachment(AttachmentKind.VOICE, TransferState.AVAILABLE, mediaType = M4A).received().waveform)
        assertNull(attachment(AttachmentKind.VOICE, TransferState.AVAILABLE, mediaType = M4A, waveform = emptyList()).received().waveform)
        assertNull(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, waveform = listOf(1, 2, 3)).received().waveform)
    }

    @Test
    fun `an outgoing portrait photo still preparing has its portrait shape from the stored size`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.PREPARING, width = 3024, height = 4032).sent()

        assertEquals(AttachmentStatus.PREPARING, ui.status)
        assertEquals(0.75f, ui.aspectRatio!!, 0.001f)
    }

    @Test
    fun `an outgoing picture asks for its thumbnail once preparation has stored it`() {
        listOf(AttachmentKind.IMAGE, AttachmentKind.VIDEO).forEach { kind ->
            val preparing = attachment(kind, TransferState.PREPARING, mediaType = mediaTypeOf(kind)).sent()
            val encrypted = attachment(kind, TransferState.ENCRYPTED, mediaType = mediaTypeOf(kind)).sent()

            assertNull("$kind", preparing.previewRef)
            assertEquals("$kind", AttachmentImageRef.preview(ITEM), encrypted.previewRef)
        }
    }

    // Receiver: file

    @Test
    fun `a remote file offers Download and carries its name`() {
        val ui = attachment(AttachmentKind.FILE, TransferState.REMOTE, mediaType = PDF, filename = "Q3 report.pdf").received()

        assertEquals(setOf(AttachmentAction.DOWNLOAD), ui.actions)
        assertEquals("Q3 report.pdf", ui.name)
        assertNull(ui.aspectRatio)
    }

    @Test
    fun `an available file offers nothing to tap, since nothing renders documents in the app`() {
        val ui = attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF).received()

        assertEquals(emptySet<AttachmentAction>(), ui.actions)
        assertNull(ui.status)
    }

    @Test
    fun `a file whose bytes are not what it claims prints what they are`() {
        val ui = attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF, sniffedType = HTML, matchesClaim = false, filename = "invoice.pdf").received()

        assertEquals(HTML, ui.shownMediaType)
        assertEquals(PDF, ui.mediaType)
        assertEquals("a file is a file whatever it holds", AttachmentKind.FILE, ui.kind)
        assertFalse(ui.typeMismatch)
        assertNull(ui.status)
        assertEquals(emptySet<AttachmentAction>(), ui.actions)
    }

    @Test
    fun `a file prints the claimed type while the bytes fit it or were not recognised`() {
        assertEquals(PDF, attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF, sniffedType = PDF, matchesClaim = true).received().shownMediaType)
        assertEquals(PDF, attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF, sniffedType = OCTET_STREAM, matchesClaim = null).received().shownMediaType)
        assertEquals(PDF, attachment(AttachmentKind.FILE, TransferState.REMOTE, mediaType = PDF).received().shownMediaType)
    }

    @Test
    fun `an image whose bytes are a document shows as a file of what they are`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, sniffedType = PDF, matchesClaim = false).received()

        assertEquals(AttachmentKind.FILE, ui.kind)
        assertTrue(ui.typeMismatch)
        assertEquals(AttachmentStatus.TYPE_MISMATCH, ui.status)
        assertEquals(PDF, ui.shownMediaType)
    }

    // Sender

    @Test
    fun `a preparing item says so by its kind and can be cancelled`() {
        AttachmentKind.entries.forEach { kind ->
            val ui = attachment(kind, TransferState.PREPARING, mediaType = mediaTypeOf(kind)).sent()

            assertEquals("$kind", setOf(AttachmentAction.CANCEL), ui.actions)
            assertEquals("$kind", AttachmentStatus.PREPARING, ui.status)
            assertEquals("$kind", kind, ui.claimedKind)
            assertNull("$kind is not readable before it is encrypted", ui.contentRef)
        }
    }

    @Test
    fun `an encrypted image waits to send, can be cancelled and already opens`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.ENCRYPTED).sent()

        assertEquals(setOf(AttachmentAction.CANCEL, AttachmentAction.OPEN), ui.actions)
        assertEquals(AttachmentStatus.WAITING_TO_SEND, ui.status)
        assertEquals(AttachmentImageRef.item(ITEM), ui.contentRef)
    }

    @Test
    fun `an uploading item shows its progress and keeps its own actions`() {
        val video = attachment(AttachmentKind.VIDEO, TransferState.UPLOADING, mediaType = MP4, transferredBytes = 800).sent()
        val voice = attachment(AttachmentKind.VOICE, TransferState.UPLOADING, mediaType = M4A, transferredBytes = 800).sent()
        val file = attachment(AttachmentKind.FILE, TransferState.UPLOADING, mediaType = PDF, transferredBytes = 800).sent()

        assertEquals(setOf(AttachmentAction.CANCEL, AttachmentAction.OPEN), video.actions)
        assertEquals(setOf(AttachmentAction.CANCEL, AttachmentAction.PLAY), voice.actions)
        assertEquals(setOf(AttachmentAction.CANCEL), file.actions)
        listOf(video, voice, file).forEach { ui ->
            assertEquals(0.8f, ui.progress!!, 0.001f)
            assertEquals(AttachmentStatus.SENDING, ui.status)
        }
    }

    @Test
    fun `an uploaded item of a message still sending says nothing of its own and can still be cancelled`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.UPLOADED).sent(MessageStatus.SENDING)

        assertEquals(setOf(AttachmentAction.CANCEL, AttachmentAction.OPEN), ui.actions)
        assertNull("the message's own status glyph says it is sending", ui.status)
        assertNull(ui.progress)
    }

    @Test
    fun `an uploaded item of a message that was sent offers no Cancel, since the descriptor has left`() {
        listOf(MessageStatus.SENT, MessageStatus.DELIVERED, MessageStatus.READ).forEach { status ->
            val ui = attachment(AttachmentKind.IMAGE, TransferState.UPLOADED).sent(status)

            assertEquals("$status", setOf(AttachmentAction.OPEN), ui.actions)
            assertNull("$status", ui.status)
        }
    }

    @Test
    fun `a failed item offers Retry and Cancel and leaves the line to the row`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.FAILED).sent(MessageStatus.FAILED)

        assertEquals(setOf(AttachmentAction.RETRY, AttachmentAction.CANCEL), ui.actions)
        assertNull("the row already reads Not sent", ui.status)
        assertNull("a failed preparation wrote no file", ui.contentRef)
    }

    @Test
    fun `an item expired before sending says so and offers Retry and Cancel`() {
        val ui = attachment(AttachmentKind.VOICE, TransferState.EXPIRED_BEFORE_SENDING, mediaType = M4A).sent(MessageStatus.FAILED)

        assertEquals(setOf(AttachmentAction.RETRY, AttachmentAction.CANCEL), ui.actions)
        assertEquals(AttachmentStatus.EXPIRED_BEFORE_SENDING, ui.status)
    }

    @Test
    fun `the receiver's states never offer the sender's actions and the other way round`() {
        val receiverStates = listOf(TransferState.REMOTE, TransferState.DOWNLOADING, TransferState.AVAILABLE, TransferState.EXPIRED, TransferState.CORRUPT, TransferState.REFUSED)
        val senderStates = TransferState.entries - receiverStates

        receiverStates.forEach { state ->
            val ui = attachment(AttachmentKind.IMAGE, state).received()
            assertFalse("$state", AttachmentAction.CANCEL in ui.actions || AttachmentAction.RETRY in ui.actions)
        }
        senderStates.forEach { state ->
            val ui = attachment(AttachmentKind.IMAGE, state).sent()
            assertFalse("$state", AttachmentAction.DOWNLOAD in ui.actions || AttachmentAction.CANCEL_DOWNLOAD in ui.actions)
        }
    }

    // Sniffed against claimed

    @Test
    fun `bytes that do not fit the kind show the item as a file that does not match its type`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, sniffedType = PDF).received()

        assertTrue(ui.typeMismatch)
        assertEquals(AttachmentKind.FILE, ui.kind)
        assertEquals(AttachmentKind.IMAGE, ui.claimedKind)
        assertEquals(AttachmentStatus.TYPE_MISMATCH, ui.status)
        assertEquals(emptySet<AttachmentAction>(), ui.actions)
        assertNull(ui.contentRef)
        assertNull(ui.previewRef)
    }

    @Test
    fun `bytes that fit the kind keep the item as it is`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, sniffedType = JPEG).received()

        assertFalse(ui.typeMismatch)
        assertEquals(AttachmentKind.IMAGE, ui.kind)
        assertEquals(setOf(AttachmentAction.OPEN), ui.actions)
    }

    @Test
    fun `fitting follows the sniffer's rule`() {
        assertTrue(fitsKind(AttachmentKind.IMAGE, JPEG, JPEG))
        assertTrue(fitsKind(AttachmentKind.IMAGE, PNG, PNG))
        assertFalse("a PNG claimed as JPEG", fitsKind(AttachmentKind.IMAGE, JPEG, PNG))
        assertFalse("HEIF is never an inline image", fitsKind(AttachmentKind.IMAGE, "image/heif", "image/heif"))
        assertTrue("an animated type fits its own bytes", fitsKind(AttachmentKind.IMAGE, "image/gif", "image/gif"))
        assertTrue(fitsKind(AttachmentKind.IMAGE, "image/webp", "image/webp"))
        assertTrue(fitsKind(AttachmentKind.IMAGE, "image/apng", PNG))
        assertFalse("an animated type over other bytes", fitsKind(AttachmentKind.IMAGE, "image/gif", PNG))
        assertTrue(fitsKind(AttachmentKind.VIDEO, MP4, MP4))
        assertFalse(fitsKind(AttachmentKind.VIDEO, MP4, "video/quicktime"))
        assertTrue(fitsKind(AttachmentKind.VOICE, M4A, MP4))
        assertTrue(fitsKind(AttachmentKind.VOICE, M4A, M4A))
        assertFalse("a voice note claiming video", fitsKind(AttachmentKind.VOICE, MP4, MP4))
        assertTrue("a file is a file whatever it holds", fitsKind(AttachmentKind.FILE, PDF, HTML))
    }

    // Shape, progress and waveform

    @Test
    fun `the aspect ratio comes from the descriptor and is held to the tile's range`() {
        assertEquals(4f / 3f, attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = 1920, height = 1440).received().aspectRatio!!, 0.001f)
        assertEquals(MAX_ASPECT_RATIO, attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = 4000, height = 1000).received().aspectRatio!!, 0.001f)
        assertEquals(MIN_ASPECT_RATIO, attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = 1000, height = 4000).received().aspectRatio!!, 0.001f)
        assertNull(attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = null, height = 100).received().aspectRatio)
        assertNull(attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = 0, height = 100).received().aspectRatio)
    }

    @Test
    fun `progress is held to one and is zero for an item of no size`() {
        assertEquals(1f, attachment(AttachmentKind.FILE, TransferState.DOWNLOADING, mediaType = PDF, transferredBytes = 1_200).received().progress!!, 0.001f)
        assertEquals(0f, attachment(AttachmentKind.FILE, TransferState.UPLOADING, mediaType = PDF, size = 0).sent().progress!!, 0.001f)
    }

    @Test
    fun `should give a wide track more bars, and a phone's as many as the tile`() {
        assertEquals(WAVEFORM_BARS, waveformBarsFor(160.dp))
        assertEquals(150, waveformBarsFor(900.dp))
    }

    @Test
    fun `fitting a waveform keeps every peak and fills the track from a short note`() {
        assertEquals("the loudest of each share", listOf(0, 255, 0, 0), fitWaveform(listOf(0, 0, 255, 0, 0, 0, 0, 0), 4))
        assertEquals("a short note is stretched", listOf(10, 10, 200, 200), fitWaveform(listOf(10, 200), 4))
        assertEquals("levels are held to a byte", listOf(255, 0), fitWaveform(listOf(300, -5), 2))
        assertEquals(emptyList<Int>(), fitWaveform(emptyList(), 4))
        assertEquals(emptyList<Int>(), fitWaveform(listOf(1, 2), 0))
    }

    @Test
    fun `a message can be cancelled while it is still sending, and not once it is sent or received`() {
        val sending = MediaSummary(listOf(attachment(AttachmentKind.FILE, TransferState.UPLOADED, mediaType = PDF).sent(MessageStatus.SENDING)))
        val sent = MediaSummary(listOf(attachment(AttachmentKind.FILE, TransferState.UPLOADED, mediaType = PDF).sent(MessageStatus.SENT)))
        val received = MediaSummary(listOf(attachment(AttachmentKind.FILE, TransferState.REMOTE, mediaType = PDF).received()))

        assertTrue(sending.canCancel)
        assertFalse(sent.canCancel)
        assertFalse(received.canCancel)
    }

    // Export

    @Test
    fun `a received item that is here offers the export menu of every kind where the conversation lets items out`() {
        AttachmentKind.entries.forEach { kind ->
            val ui = attachment(kind, TransferState.AVAILABLE, mediaType = mediaTypeOf(kind)).received(canExport = true)

            assertTrue("$kind", AttachmentAction.EXPORT in ui.actions)
        }
        // A file card keeps no other action: its tap is the menu's
        assertEquals(setOf(AttachmentAction.EXPORT), attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF).received(canExport = true).actions)
        // An image keeps its viewer beside the menu
        assertEquals(setOf(AttachmentAction.OPEN, AttachmentAction.EXPORT), attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE).received(canExport = true).actions)
    }

    @Test
    fun `an item whose bytes do not fit its kind still offers the export menu, as the file it shows as`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, sniffedType = PDF, matchesClaim = false).received(canExport = true)

        assertEquals(AttachmentKind.FILE, ui.kind)
        assertEquals(setOf(AttachmentAction.EXPORT), ui.actions)
    }

    @Test
    fun `no export is offered in a conversation that lets nothing out, such as a whistle`() {
        val received = attachment(AttachmentKind.FILE, TransferState.AVAILABLE, mediaType = PDF).received(canExport = false)
        val sent = attachment(AttachmentKind.FILE, TransferState.UPLOADED, mediaType = PDF)
            .toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.SENT, canExport = false)

        assertFalse("received", AttachmentAction.EXPORT in received.actions)
        assertFalse("sent", AttachmentAction.EXPORT in sent.actions)
    }

    @Test
    fun `no export is offered for a received item that is not on this device or sits in a sender's state`() {
        val notHere = listOf(TransferState.REMOTE, TransferState.DOWNLOADING, TransferState.EXPIRED, TransferState.CORRUPT, TransferState.REFUSED)
        notHere.forEach { state ->
            val ui = attachment(AttachmentKind.VIDEO, state, mediaType = MP4).received(canExport = true)

            assertFalse("$state", AttachmentAction.EXPORT in ui.actions)
        }
        listOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED).forEach { state ->
            val ui = attachment(AttachmentKind.FILE, state, mediaType = PDF).received(canExport = true)

            assertFalse("sender's $state", AttachmentAction.EXPORT in ui.actions)
        }
    }

    @Test
    fun `an item this device sent offers the export menu from its encryption on, a file included, so it can be downloaded again`() {
        listOf(TransferState.ENCRYPTED, TransferState.UPLOADING, TransferState.UPLOADED).forEach { state ->
            AttachmentKind.entries.forEach { kind ->
                val ui = toAttachmentUiOf(attachment(kind, state, mediaType = mediaTypeOf(kind)), isOwn = true)

                assertTrue("$state $kind", AttachmentAction.EXPORT in ui.actions)
            }
            // A sent file keeps the tap of its card as the menu's
            assertTrue(AttachmentAction.EXPORT in toAttachmentUiOf(attachment(AttachmentKind.FILE, state, mediaType = PDF), isOwn = true).actions)
        }
    }

    @Test
    fun `no export is offered for an item this device sent that is not prepared or failed`() {
        listOf(TransferState.PREPARING, TransferState.FAILED, TransferState.EXPIRED_BEFORE_SENDING).forEach { state ->
            val ui = toAttachmentUiOf(attachment(AttachmentKind.IMAGE, state), isOwn = true)

            assertFalse("$state", AttachmentAction.EXPORT in ui.actions)
        }
    }

    @Test
    fun `an item of our own that is available, as the note to self keeps it, opens and exports like a received one`() {
        val ui = toAttachmentUiOf(attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE), isOwn = true)

        assertEquals(setOf(AttachmentAction.OPEN, AttachmentAction.EXPORT), ui.actions)
        assertTrue(ui.contentRef != null)
    }

    // Time

    @Test
    fun `playback time reads as minutes and seconds, with hours only from an hour`() {
        assertEquals("0:00", formatPlaybackTime(0))
        assertEquals("0:07", formatPlaybackTime(7_400))
        assertEquals("1:00", formatPlaybackTime(59_600))
        assertEquals("12:05", formatPlaybackTime(725_000))
        assertEquals("1:00:00", formatPlaybackTime(3_600_000))
        assertEquals("0:00", formatPlaybackTime(-5))
    }

    /** The item as a bubble on the receiving side draws it; a received message is `DELIVERED`. */
    // Whistle threads

    @Test
    fun `an organisation image takes the one fixed tile shape whatever its size, and offers only Download`() {
        listOf(2048 to 1536, 1536 to 2048, 2560 to 64, 0 to 0).forEach { (width, height) ->
            val ui = attachment(AttachmentKind.IMAGE, TransferState.REMOTE, width = width, height = height, size = 2_097_152)
                .toAttachmentUi(MESSAGE, isOwn = false, messageStatus = MessageStatus.DELIVERED, canExport = false, isWhistle = true)

            assertEquals("$width x $height", AttachmentBubbleDefaults.ORGANISATION_IMAGE_ASPECT_RATIO, ui.aspectRatio!!, 0f)
            assertEquals("$width x $height", setOf(AttachmentAction.DOWNLOAD), ui.actions)
        }
    }

    @Test
    fun `a downloaded organisation image opens in the viewer and offers no export`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.AVAILABLE, width = 2048, height = 1536)
            .toAttachmentUi(MESSAGE, isOwn = false, messageStatus = MessageStatus.DELIVERED, canExport = false, isWhistle = true)

        assertEquals(setOf(AttachmentAction.OPEN), ui.actions)
        assertEquals(AttachmentImageRef.item(ITEM), ui.contentRef)
    }

    @Test
    fun `a source's own whistle item says what the organisation's gateway reported`() {
        val told = mapOf(
            PeerFetchState.REFUSED to AttachmentStatus.NOT_ACCEPTED_BY_ORGANISATION,
            PeerFetchState.EXPIRED to AttachmentStatus.EXPIRED,
            PeerFetchState.CORRUPT to AttachmentStatus.UNOPENABLE_BY_ORGANISATION,
        )
        told.forEach { (state, status) ->
            val ui = attachment(AttachmentKind.FILE, TransferState.UPLOADED, mediaType = PDF, peerFetchState = state)
                .toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.DELIVERED, isWhistle = true)

            assertEquals("$state", status, ui.status)
        }
    }

    @Test
    fun `a source's own whistle item says nothing before a report, and its own image keeps its shape`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.UPLOADED, width = 2048, height = 1024, peerFetchState = PeerFetchState.NONE)
            .toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.DELIVERED, isWhistle = true)

        assertNull(ui.status)
        assertEquals(2f, ui.aspectRatio!!, 0f)
    }

    @Test
    fun `a source's own whistle item says nothing once the organisation fetched it`() {
        val ui = attachment(AttachmentKind.IMAGE, TransferState.UPLOADED, peerFetchState = PeerFetchState.FETCHED)
            .toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.DELIVERED, isWhistle = true)

        assertNull(ui.status)
    }

    @Test
    fun `a gateway report says nothing outside a whistle thread`() {
        val ui = attachment(AttachmentKind.FILE, TransferState.UPLOADED, mediaType = PDF, peerFetchState = PeerFetchState.REFUSED)
            .toAttachmentUi(MESSAGE, isOwn = true, messageStatus = MessageStatus.DELIVERED, isWhistle = false)

        assertNull(ui.status)
    }

    private fun Attachment.received(canExport: Boolean = false): AttachmentUi = toAttachmentUi(MESSAGE, isOwn = false, messageStatus = MessageStatus.DELIVERED, canExport = canExport)

    /** The item as a bubble of a direct chat draws it, on [isOwn]'s side. */
    private fun toAttachmentUiOf(attachment: Attachment, isOwn: Boolean): AttachmentUi = attachment.toAttachmentUi(MESSAGE, isOwn = isOwn, messageStatus = MessageStatus.SENT, canExport = true)

    /** The item as our own bubble draws it, under a message still [status]. */
    private fun Attachment.sent(status: MessageStatus = MessageStatus.SENDING): AttachmentUi = toAttachmentUi(MESSAGE, isOwn = true, messageStatus = status)

    private fun attachment(
        kind: AttachmentKind,
        state: TransferState,
        mediaType: String = JPEG,
        sniffedType: String? = null,
        matchesClaim: Boolean? = null,
        filename: String? = null,
        size: Long = 1_000,
        width: Int? = 1600,
        height: Int? = 1200,
        durationMs: Long? = null,
        transferredBytes: Long = 0,
        waveform: List<Int>? = null,
        peerFetchState: PeerFetchState? = null,
    ) = Attachment(
        id = ITEM,
        index = 0,
        kind = kind,
        mediaType = mediaType,
        sniffedType = sniffedType,
        filename = filename,
        size = size,
        width = width,
        height = height,
        durationMs = durationMs,
        transferState = state,
        transferredBytes = transferredBytes,
        peerFetchState = peerFetchState,
        waveform = waveform,
        matchesClaim = matchesClaim,
    )

    private fun mediaTypeOf(kind: AttachmentKind) = when (kind) {
        AttachmentKind.IMAGE -> JPEG
        AttachmentKind.VIDEO -> MP4
        AttachmentKind.VOICE -> M4A
        AttachmentKind.FILE -> PDF
    }

    private companion object {
        const val MESSAGE = "message-1"
        const val ITEM = "item-1"
        const val JPEG = "image/jpeg"
        const val PNG = "image/png"
        const val MP4 = "video/mp4"
        const val M4A = "audio/mp4"
        const val PDF = "application/pdf"
        const val HTML = "text/html"
        const val OCTET_STREAM = "application/octet-stream"
    }
}
