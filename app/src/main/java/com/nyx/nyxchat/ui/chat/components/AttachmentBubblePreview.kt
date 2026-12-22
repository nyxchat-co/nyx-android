package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.chat.toAttachmentUi
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

/**
 * Attachment bubbles on both sides, in the states a tile has to hold: a remote image with its
 * Download control, a downloading video and a downloading file with the stop on their rings, a
 * voice note mid-playback over its waveform, a file whose bytes are not what it claims, and the
 * sender's own items from "Preparing" to "Waiting to send", a failed message with its reason, and
 * one expired before sending. The pictures themselves stay blank here, since no preview can
 * decrypt an item; what is being checked is the frame, the overlays and the lines around them,
 * and that the tiles keep their shape under RTL and large text.
 */
@Composable
private fun AttachmentSample(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        OtherMessageRow(
            content = "The second page is the one I meant.",
            time = "09:14",
            senderName = "Aleksandra Petrović-Nikolić",
            showSenderName = true,
            startsRun = true,
            media = received(
                item(kind = AttachmentKind.IMAGE, state = TransferState.REMOTE, width = 1920, height = 1440, size = 482_113),
                item(kind = AttachmentKind.FILE, state = TransferState.REMOTE, name = "Q3 report.pdf", mediaType = "application/pdf", size = 30_000),
            ),
        )

        OtherMessageRow(
            content = "",
            time = "09:15",
            startsRun = false,
            media = received(
                item(kind = AttachmentKind.VIDEO, state = TransferState.DOWNLOADING, width = 1280, height = 720, size = 8_400_000, transferred = 3_100_000, durationMs = 47_000),
                item(kind = AttachmentKind.FILE, state = TransferState.DOWNLOADING, name = "deck.pptx", mediaType = "application/vnd.openxmlformats-officedocument.presentationml.presentation", size = 4_200_000, transferred = 1_000_000),
            ),
        )

        OtherMessageRow(
            content = "",
            time = "09:16",
            startsRun = false,
            media = received(
                item(kind = AttachmentKind.VOICE, state = TransferState.AVAILABLE, mediaType = "audio/mp4", size = 29_600, durationMs = 7_400, waveform = SAMPLE_WAVEFORM),
            ),
            playback = PlaybackUi(attachmentId = "item-0", isPlaying = true, positionMs = 2_300, durationMs = 7_400),
        )

        OtherMessageRow(
            content = "",
            time = "09:17",
            startsRun = false,
            media = received(
                item(kind = AttachmentKind.IMAGE, state = TransferState.EXPIRED, width = 1200, height = 1600, size = 220_000),
                item(kind = AttachmentKind.IMAGE, state = TransferState.CORRUPT, width = 4000, height = 1000, size = 220_000),
                item(kind = AttachmentKind.FILE, state = TransferState.AVAILABLE, name = "invoice.pdf", mediaType = "application/pdf", sniffedType = "text/html", matchesClaim = false, size = 1_200_000),
            ),
        )

        OwnMessageRow(
            content = "Sending these now.",
            time = "09:18",
            status = MessageStatus.SENDING,
            startsRun = true,
            media = sent(
                MessageStatus.SENDING,
                item(kind = AttachmentKind.VIDEO, state = TransferState.PREPARING, width = 1920, height = 1080, size = 0, durationMs = 61_000),
                item(kind = AttachmentKind.IMAGE, state = TransferState.UPLOADING, width = 1440, height = 1920, size = 1_900_000, transferred = 700_000),
                item(kind = AttachmentKind.FILE, state = TransferState.ENCRYPTED, name = "notes.txt", mediaType = "text/plain", size = 2_048),
            ),
            onCancelClick = {},
        )

        OwnMessageRow(
            content = "",
            time = "09:19",
            status = MessageStatus.FAILED,
            startsRun = false,
            media = sent(
                MessageStatus.FAILED,
                item(kind = AttachmentKind.FILE, state = TransferState.FAILED, name = "scan.pdf", mediaType = "application/pdf", size = 3_000_000),
                failure = AttachmentSendFailure.DAILY_LIMIT,
            ),
            onRetryClick = {},
            onCancelClick = {},
        )

        OwnMessageRow(
            content = "",
            time = "09:20",
            status = MessageStatus.FAILED,
            startsRun = false,
            media = sent(
                MessageStatus.FAILED,
                item(kind = AttachmentKind.VOICE, state = TransferState.EXPIRED_BEFORE_SENDING, mediaType = "audio/mp4", size = 40_000, durationMs = 12_000, waveform = SAMPLE_WAVEFORM),
            ),
            onRetryClick = {},
            onCancelClick = {},
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSamplePreview() {
    MyApplicationTheme {
        AttachmentSample()
    }
}

private fun received(vararg items: Attachment): MediaSummary = MediaSummary(items.mapIndexed { index, item -> item.copy(id = "item-$index", index = index).toAttachmentUi("message-1", isOwn = false, MessageStatus.DELIVERED) })

private fun sent(status: MessageStatus, vararg items: Attachment, failure: AttachmentSendFailure? = null): MediaSummary = MediaSummary(
    items = items.mapIndexed { index, item -> item.copy(id = "own-$index", index = index).toAttachmentUi("message-2", isOwn = true, status) },
    failure = failure,
)

private fun item(
    kind: AttachmentKind,
    state: TransferState,
    size: Long,
    mediaType: String = if (kind == AttachmentKind.VIDEO) "video/mp4" else "image/jpeg",
    sniffedType: String? = null,
    matchesClaim: Boolean? = null,
    name: String? = null,
    width: Int? = null,
    height: Int? = null,
    durationMs: Long? = null,
    transferred: Long = 0L,
    waveform: List<Int>? = null,
    peerFetchState: PeerFetchState? = null,
): Attachment = Attachment(
    id = "",
    index = 0,
    kind = kind,
    mediaType = mediaType,
    sniffedType = sniffedType,
    filename = name,
    size = size,
    width = width,
    height = height,
    durationMs = durationMs,
    transferState = state,
    transferredBytes = transferred,
    peerFetchState = peerFetchState,
    waveform = waveform,
    matchesClaim = matchesClaim,
)

/**
 * A whistle thread as the source sees it (`docs/protocols/attachments.md`, "`delivered` and `fetch-status`"): the organisation's image
 * at its one fixed shape with only its Download control, and the source's own items with what the
 * gateway reported about each, and a send it did not accept.
 */
@Composable
private fun WhistleAttachmentSample(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        OtherMessageRow(
            content = "Is this the room you meant?",
            time = "10:02",
            senderName = "Nyx Demo Desk",
            showSenderName = true,
            startsRun = true,
            media = MediaSummary(
                listOf(
                    item(kind = AttachmentKind.IMAGE, state = TransferState.REMOTE, width = 2560, height = 640, size = 2_097_152)
                        .copy(id = "org-0")
                        .toAttachmentUi("message-3", isOwn = false, MessageStatus.DELIVERED, canExport = false, isWhistle = true),
                ),
            ),
        )

        OwnMessageRow(
            content = "",
            time = "10:05",
            status = MessageStatus.DELIVERED,
            startsRun = true,
            media = MediaSummary(
                listOf(
                    PeerFetchState.FETCHED to "document.pdf",
                    PeerFetchState.REFUSED to "document.zip",
                    PeerFetchState.CORRUPT to "document.docx",
                ).mapIndexed { index, (state, name) ->
                    item(kind = AttachmentKind.FILE, state = TransferState.UPLOADED, name = name, mediaType = "application/pdf", size = 120_000, peerFetchState = state)
                        .copy(id = "own-whistle-$index", index = index)
                        .toAttachmentUi("message-4", isOwn = true, MessageStatus.DELIVERED, isWhistle = true)
                },
            ),
        )

        OwnMessageRow(
            content = "",
            time = "10:06",
            status = MessageStatus.FAILED,
            startsRun = false,
            media = sent(
                MessageStatus.FAILED,
                item(kind = AttachmentKind.IMAGE, state = TransferState.FAILED, width = 2048, height = 1536, size = 2_400_000),
                failure = AttachmentSendFailure.NOT_ACCEPTED,
            ),
            onRetryClick = {},
            onCancelClick = {},
        )
    }
}

@Preview(name = "Whistle, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Whistle, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Whistle, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Whistle, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleAttachmentSamplePreview() {
    MyApplicationTheme {
        WhistleAttachmentSample()
    }
}

/**
 * Albums of two, three, four and six items (`docs/protocols/attachments.md`, "On the device"): each layout, the dots under a
 * message of several pages, a downloading cell and a damaged one with its line under the grid.
 */
@Composable
private fun AlbumSample(modifier: Modifier = Modifier) {
    fun photos(count: Int, vararg special: Pair<Int, Attachment>) = Array(count) { index ->
        special.firstOrNull { it.first == index }?.second
            ?: item(kind = AttachmentKind.IMAGE, state = TransferState.AVAILABLE, width = 1600, height = 1200, size = 300_000)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(vertical = Dimensions.spacingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.messageRowSpacing),
    ) {
        listOf(
            received(*photos(2)),
            received(*photos(3, 1 to item(kind = AttachmentKind.VIDEO, state = TransferState.AVAILABLE, width = 1280, height = 720, size = 8_000_000, durationMs = 47_000))),
            received(*photos(4, 2 to item(kind = AttachmentKind.IMAGE, state = TransferState.DOWNLOADING, width = 1600, height = 1200, size = 900_000, transferred = 300_000))),
            received(*photos(6, 1 to item(kind = AttachmentKind.IMAGE, state = TransferState.CORRUPT, width = 1600, height = 1200, size = 300_000))),
        ).forEachIndexed { index, media ->
            OtherMessageRow(
                content = if (index == 3) "Six from the trip" else "",
                time = "11:0$index",
                senderName = "Aleksandra Petrović-Nikolić",
                showSenderName = index == 0,
                startsRun = index == 0,
                media = media,
            )
        }
    }
}

@Preview(name = "Album, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Album, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Album, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Album, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AlbumSamplePreview() {
    MyApplicationTheme {
        AlbumSample()
    }
}

/** A spoken phrase's peaks, as the recorder samples them: quiet, three bursts, quiet. */
private val SAMPLE_WAVEFORM: List<Int> = listOf(
    8, 12, 40, 120, 200, 180, 90, 30, 10, 6,
    15, 80, 160, 230, 210, 150, 60, 20, 8, 5,
    30, 110, 190, 250, 220, 140, 70, 25, 9, 4,
    12, 60, 130, 100, 50, 18, 7, 5, 3, 2,
)
