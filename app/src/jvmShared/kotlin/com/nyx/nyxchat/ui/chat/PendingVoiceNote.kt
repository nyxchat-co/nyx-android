package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable

/**
 * The recorded voice note the composer holds to send (`docs/protocols/attachments.md`, "On the device"), as its chip
 * shows it. The draft itself, with its key, stays in the ViewModel; this carries only what the chip shows and the player needs to name it.
 *
 * @property durationMs how long the note is, 1 s to 30 min
 * @property id what the player opens the draft by, and what [PlaybackUi.attachmentId] reads while it plays
 * @property waveform the levels the recording made, 0 to 255, fitted to the bars the strip draws; null for none
 */
@Immutable
data class PendingVoiceNote(
    val durationMs: Long,
    val id: String = "",
    val waveform: List<Int>? = null,
)
