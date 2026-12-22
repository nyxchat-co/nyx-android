package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.data.attachments.crypto.MediaSniffer
import com.nyx.nyxchat.data.attachments.crypto.SniffedType
import com.nyx.nyxchat.data.local.database.entity.AttachmentSummary
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerFetchState
import com.nyx.nyxchat.domain.attachment.model.TransferState

/**
 * Maps `attachments` rows to the domain [Attachment].
 *
 * The enum columns are read leniently (`docs/protocols/attachments.md`, "On the device"): a name this build does not know
 * falls back instead of throwing, so one odd row never fails the whole message list. An unknown
 * kind reads as [AttachmentKind.FILE], the kind that is shown without decoding anything; an
 * unknown transfer state as [TransferState.FAILED], which starts no transfer and is never
 * [TransferState.AVAILABLE]; an unknown peer fetch state as [PeerFetchState.NONE].
 *
 * The sniffed type is held against the claimed one here, by the sniffer's own rule
 * ([MediaSniffer.matchesClaim]), so the bubble says what the bytes are without knowing the rule.
 */
object AttachmentMapper {

    fun toDomainModel(summary: AttachmentSummary): Attachment = Attachment(
        id = summary.id,
        index = summary.itemIndex,
        kind = enumOrDefault(summary.kind, AttachmentKind.FILE),
        mediaType = summary.mediaType,
        sniffedType = summary.sniffedType,
        filename = summary.filename,
        size = summary.size,
        width = summary.width,
        height = summary.height,
        durationMs = summary.durationMs,
        transferState = enumOrDefault(summary.transferState, TransferState.FAILED),
        transferredBytes = summary.transferredBytes,
        peerFetchState = summary.peerFetchState?.let { enumOrDefault(it, PeerFetchState.NONE) },
        waveform = summary.preview?.waveform?.map { it.toInt() and UNSIGNED_BYTE },
        matchesClaim = matchesClaim(summary.mediaType, summary.sniffedType),
    )

    /** A message's items in item order, whatever order the rows came in. */
    fun toDomainModels(summaries: List<AttachmentSummary>): List<Attachment> = summaries.sortedBy { it.itemIndex }.map { toDomainModel(it) }

    /**
     * Whether bytes sniffed as [sniffedType] are what [mediaType] claims: null while nothing was
     * sniffed, and when the sniffer recognised nothing ([SniffedType.UNKNOWN]) or named a type this
     * build does not know, since neither says anything of the claim.
     */
    private fun matchesClaim(mediaType: String, sniffedType: String?): Boolean? {
        val sniffed = SniffedType.entries.firstOrNull { it.mediaType == sniffedType } ?: return null
        if (sniffed == SniffedType.UNKNOWN) return null
        return MediaSniffer.matchesClaim(mediaType, sniffed)
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(name: String, default: E): E = enumValues<E>().firstOrNull { it.name == name } ?: default

    private const val UNSIGNED_BYTE = 0xFF
}
