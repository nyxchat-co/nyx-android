package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadSettings
import com.nyx.nyxchat.domain.attachment.repository.AutoDownloadSettingsRepository
import com.nyx.nyxchat.domain.model.ConversationType
import javax.inject.Inject
import javax.inject.Singleton

/** The network a download would run on, as automatic downloads see it (`docs/protocols/attachments.md`, "On the device"). */
enum class DownloadNetwork {
    /** No network, or one the system blocks for this app. */
    NONE,

    /** Cellular, a metered hotspot, or any network not marked unmetered. */
    METERED,

    /** Wi-Fi or Ethernet marked unmetered. */
    UNMETERED,
}

/** What the policy says of one item now. */
enum class AutoDownloadDecision {
    /** Download it now; it counts against its sender's daily cap. */
    DOWNLOAD,

    /** Not on this network: the next network decides again. */
    WAIT,

    /** It waits for a tap: never automatic here, or its sender's cap for the day is spent. */
    TAP,
}

/**
 * The automatic downloads' policy (`docs/protocols/attachments.md`, "On the device"): the rule of each
 * item is its cell of the auto-download settings ([AutoDownloadSettingsRepository], with the
 * defaults of [AutoDownloadSettings.DEFAULTS]), never in a whistle thread, and never for a direct
 * image over 10 MiB, measured on `padded_size`, which bounds what the download moves; a sender's
 * `size` is only a claim about the content.
 *
 * On top of the rules, at most [DAILY_CAP_PER_SENDER] items a day from one sender DID download on
 * their own, so a hostile contact cannot spend this device's grants
 * with descriptors that fetch themselves. The counts are kept on the device per UTC day
 * ([AutoDownloadCounts]), so a new process on the same day goes on from them. Only what the policy
 * lets download counts.
 */
@Singleton
class AutoDownloadPolicy @Inject constructor(
    private val settings: AutoDownloadSettingsRepository,
    private val counts: AutoDownloadCounts,
) {
    /** The rule for an item of [kind] whose `padded_size` is [paddedSize], in a [conversation]. */
    suspend fun rule(conversation: ConversationType, kind: AttachmentKind, paddedSize: Long): AutoDownloadRule {
        if (conversation == ConversationType.DIRECT && kind == AttachmentKind.IMAGE && paddedSize > AutoDownloadSettings.DIRECT_IMAGE_MAX_BYTES) return AutoDownloadRule.NEVER
        return settings.settings().rule(conversation, kind)
    }

    /**
     * Whether an item of [kind] and [paddedSize] from [senderDid], in a [conversation], downloads on
     * [network] now. A [AutoDownloadDecision.DOWNLOAD] is counted against [senderDid]'s cap for the day.
     */
    suspend fun decide(conversation: ConversationType, kind: AttachmentKind, paddedSize: Long, network: DownloadNetwork, senderDid: String): AutoDownloadDecision {
        val rule = rule(conversation, kind, paddedSize)
        if (rule == AutoDownloadRule.NEVER) return AutoDownloadDecision.TAP
        if (!allows(rule, network)) return AutoDownloadDecision.WAIT
        return if (counts.take(senderDid, DAILY_CAP_PER_SENDER)) AutoDownloadDecision.DOWNLOAD else AutoDownloadDecision.TAP
    }

    companion object {
        /** Automatic downloads a day from one sender DID. */
        const val DAILY_CAP_PER_SENDER = 50

        /** Whether [rule] lets an item move on [network]; it counts nothing. */
        fun allows(rule: AutoDownloadRule, network: DownloadNetwork): Boolean = when (rule) {
            AutoDownloadRule.ALWAYS -> network != DownloadNetwork.NONE
            AutoDownloadRule.UNMETERED_ONLY -> network == DownloadNetwork.UNMETERED
            AutoDownloadRule.NEVER -> false
        }
    }
}
