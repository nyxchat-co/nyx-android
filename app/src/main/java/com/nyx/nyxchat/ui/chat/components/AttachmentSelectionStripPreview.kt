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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.ui.chat.AttachmentOrigin
import com.nyx.nyxchat.ui.chat.PendingAttachment
import com.nyx.nyxchat.ui.chat.PendingVoiceNote
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

private val previewItems = listOf(
    PendingAttachment("nyx-capture://1", AttachmentKind.IMAGE, AttachmentOrigin.CAMERA),
    PendingAttachment("file:///tmp/1.mp4", AttachmentKind.VIDEO, AttachmentOrigin.CAMERA, size = 48_200_000),
    PendingAttachment("content://media/picker/5", AttachmentKind.VIDEO, AttachmentOrigin.PHOTO_PICKER, displayName = "PXL_20261005_143012.mp4", size = 61_700_000),
    PendingAttachment("content://media/picker/1", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "IMG_20261006_091533.jpg", size = 3_480_000),
    PendingAttachment("content://media/picker/2", AttachmentKind.IMAGE, AttachmentOrigin.PHOTO_PICKER, displayName = "PXL_20261005_201112.jpg", size = 2_100_000, sendAsFile = true),
    PendingAttachment("content://media/picker/3", AttachmentKind.FILE, AttachmentOrigin.PHOTO_PICKER, displayName = "dance.gif", size = 640_000),
    PendingAttachment("content://com.android.providers.downloads.documents/document/4", AttachmentKind.FILE, AttachmentOrigin.DOCUMENT, displayName = "contract_v2.pdf", size = 184_000),
)

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSelectionStripPreview() {
    MyApplicationTheme {
        AttachmentSelectionStrip(
            items = previewItems,
            onRemove = {},
            onSendAsFileChange = { _, _ -> },
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingSmall),
        )
    }
}

/** Files only: no picked photo among the items, so no chip opens a "Send as file" row. */
@Preview(name = "Files only", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSelectionStripFilesPreview() {
    MyApplicationTheme {
        AttachmentSelectionStrip(
            items = previewItems.filter { it.kind == AttachmentKind.FILE },
            onRemove = {},
            onSendAsFileChange = { _, _ -> },
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingSmall),
        )
    }
}

/** A recorded voice note, which goes alone: its chip with its length and remove button. */
@Preview(name = "Voice note", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Voice note, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Voice note, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSelectionStripVoicePreview() {
    MyApplicationTheme {
        AttachmentSelectionStrip(
            items = emptyList(),
            onRemove = {},
            onSendAsFileChange = { _, _ -> },
            voiceNote = PendingVoiceNote(durationMs = 74_000),
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingSmall),
        )
    }
}

/** A held voice note in a whistle thread: the voice warning of the attachments protocol under its chip. */
@Preview(name = "Whistle voice note, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Whistle voice note, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Whistle voice note, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Whistle voice note, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSelectionStripWhistleVoicePreview() {
    MyApplicationTheme {
        AttachmentSelectionStrip(
            items = emptyList(),
            onRemove = {},
            onSendAsFileChange = { _, _ -> },
            voiceNote = PendingVoiceNote(durationMs = 74_000),
            offersSendAsFile = false,
            warning = stringResource(R.string.attachment_whistle_warning_voice),
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(vertical = Dimensions.spacingSmall),
        )
    }
}

/** A held voice note that can be played: paused at the start, and open and playing at 1.5x. */
@Preview(name = "Voice player, paused", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Voice player, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Voice player, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Voice player, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AttachmentSelectionStripVoicePlayerPreview() {
    MyApplicationTheme {
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
            for (playback in listOf(null, PlaybackUi("draft-1", isPlaying = true, positionMs = 31_000, durationMs = 74_000, speed = 1.5f))) {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = PendingVoiceNote(durationMs = 74_000, id = "draft-1", waveform = List(40) { 30 + (it * 37) % 200 }),
                    voicePlayback = { playback },
                    onVoicePlay = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background),
                )
            }
        }
    }
}
