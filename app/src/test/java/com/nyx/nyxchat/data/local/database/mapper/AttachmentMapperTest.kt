package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.local.database.entity.AttachmentSummary
import com.nyx.nyxchat.data.local.database.entity.AttachmentWaveform
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [AttachmentMapper]: an `attachments` row as the domain sees it. The enum columns are read
 * leniently (`docs/protocols/attachments.md`, "On the device"): a value this build does not know maps to a fixed fallback
 * instead of throwing, so one odd row never takes a whole chat down with it. The waveform of a
 * voice note comes along as levels, and the sniffed type is held against the claim by the
 * sniffer's own rule.
 */
class AttachmentMapperTest {

    @Test
    fun `should map every column of a row`() {
        // When
        val attachment = AttachmentMapper.toDomainModel(
            summary(
                kind = "VIDEO",
                filename = null,
                width = 1_280,
                height = 720,
                durationMs = 12_345,
                transferState = "DOWNLOADING",
                transferredBytes = 65_552,
                peerFetchState = "FETCHED",
            ),
        )

        // Then
        assertEquals(
            Attachment(
                id = "att-0",
                index = 0,
                kind = AttachmentKind.VIDEO,
                mediaType = "video/mp4",
                sniffedType = "video/mp4",
                filename = null,
                size = 5_000_000,
                width = 1_280,
                height = 720,
                durationMs = 12_345,
                transferState = TransferState.DOWNLOADING,
                transferredBytes = 65_552,
                peerFetchState = PeerFetchState.FETCHED,
                waveform = null,
                matchesClaim = true,
            ),
            attachment,
        )
    }

    @Test
    fun `should read every kind, transfer state and peer fetch state this build writes`() {
        AttachmentKind.entries.forEach { kind ->
            assertEquals(kind, AttachmentMapper.toDomainModel(summary(kind = kind.name)).kind)
        }
        TransferState.entries.forEach { state ->
            assertEquals(state, AttachmentMapper.toDomainModel(summary(transferState = state.name)).transferState)
        }
        PeerFetchState.entries.forEach { state ->
            assertEquals(state, AttachmentMapper.toDomainModel(summary(peerFetchState = state.name)).peerFetchState)
        }
    }

    @Test
    fun `should read an unknown kind as a file`() {
        assertEquals(AttachmentKind.FILE, AttachmentMapper.toDomainModel(summary(kind = "STICKER")).kind)
    }

    @Test
    fun `should read an unknown transfer state as failed`() {
        assertEquals(TransferState.FAILED, AttachmentMapper.toDomainModel(summary(transferState = "QUEUED")).transferState)
    }

    @Test
    fun `should read an unknown peer fetch state as none, and a missing one as not tracked`() {
        assertEquals(PeerFetchState.NONE, AttachmentMapper.toDomainModel(summary(peerFetchState = "PURGED")).peerFetchState)
        assertNull(AttachmentMapper.toDomainModel(summary(peerFetchState = null)).peerFetchState)
    }

    @Test
    fun `should carry a voice note's waveform as levels from 0 to 255, and none for an item without one`() {
        val voice = AttachmentMapper.toDomainModel(summary(kind = "VOICE", mediaType = "audio/mp4", waveform = byteArrayOf(0, 127, -1, -128)))

        assertEquals(listOf(0, 127, 255, 128), voice.waveform)
        assertNull("no preview row", AttachmentMapper.toDomainModel(summary(kind = "VOICE", mediaType = "audio/mp4")).waveform)
        assertNull("a preview row with a thumbnail only", AttachmentMapper.toDomainModel(summary(kind = "IMAGE").copy(preview = AttachmentWaveform(null))).waveform)
    }

    @Test
    fun `should hold the sniffed type against the claim by the sniffer's rule, and nothing when nothing was recognised`() {
        assertEquals(false, AttachmentMapper.toDomainModel(summary(kind = "FILE", mediaType = "application/pdf", sniffedType = "text/html")).matchesClaim)
        assertEquals(true, AttachmentMapper.toDomainModel(summary(kind = "FILE", mediaType = "application/pdf", sniffedType = "application/pdf")).matchesClaim)
        assertEquals("an MP4 brand confirms audio/mp4 too", true, AttachmentMapper.toDomainModel(summary(kind = "VOICE", mediaType = "audio/mp4", sniffedType = "video/mp4")).matchesClaim)
        assertNull("nothing recognised confirms nothing and denies nothing", AttachmentMapper.toDomainModel(summary(kind = "FILE", mediaType = "audio/mpeg", sniffedType = "application/octet-stream")).matchesClaim)
        assertNull("not sniffed yet", AttachmentMapper.toDomainModel(summary(kind = "FILE", mediaType = "application/pdf", sniffedType = null)).matchesClaim)
        assertNull("a type this build does not know", AttachmentMapper.toDomainModel(summary(kind = "FILE", mediaType = "application/pdf", sniffedType = "application/x-nyx-future")).matchesClaim)
    }

    @Test
    fun `should put a message's attachments in item order`() {
        // When
        val attachments = AttachmentMapper.toDomainModels(
            listOf(
                summary(id = "att-2", itemIndex = 2),
                summary(id = "att-0", itemIndex = 0),
                summary(id = "att-1", itemIndex = 1),
            ),
        )

        // Then
        assertEquals(listOf("att-0", "att-1", "att-2"), attachments.map { it.id })
        assertEquals(listOf(0, 1, 2), attachments.map { it.index })
    }

    private fun summary(
        id: String = "att-0",
        itemIndex: Int = 0,
        kind: String = "IMAGE",
        mediaType: String = if (kind == "VIDEO") "video/mp4" else "image/jpeg",
        sniffedType: String? = mediaType,
        filename: String? = "photo.jpg",
        width: Int? = 640,
        height: Int? = 480,
        durationMs: Long? = null,
        transferState: String = "AVAILABLE",
        transferredBytes: Long = 0,
        peerFetchState: String? = null,
        waveform: ByteArray? = null,
    ) = AttachmentSummary(
        id = id,
        messageId = "message-1",
        itemIndex = itemIndex,
        kind = kind,
        mediaType = mediaType,
        sniffedType = sniffedType,
        filename = filename,
        size = if (kind == "VIDEO") 5_000_000 else 1_000,
        width = width,
        height = height,
        durationMs = durationMs,
        transferState = transferState,
        transferredBytes = transferredBytes,
        peerFetchState = peerFetchState,
        preview = waveform?.let { AttachmentWaveform(it) },
    )
}
