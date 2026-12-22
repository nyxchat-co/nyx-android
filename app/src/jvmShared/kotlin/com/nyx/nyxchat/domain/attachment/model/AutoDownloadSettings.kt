package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.ConversationType

/** What one cell of the auto-download settings says (`docs/protocols/attachments.md`, "On the device"): when an item of a kind downloads with no tap. */
enum class AutoDownloadRule {
    /** On any network. */
    ALWAYS,

    /** On a network marked unmetered only. */
    UNMETERED_ONLY,

    /** Never: it waits for a tap. */
    NEVER,
}

/**
 * The auto-download settings (`docs/protocols/attachments.md`, "On the device"): a rule for each kind of item, in direct
 * conversations and in groups. Whistle threads have none: an organisation's image waits for the
 * source's tap, whatever the settings say.
 *
 * | Conversation | voice | image | video | file |
 * |---|---|---|---|---|
 * | Direct | Always | Always if ≤ 10 MiB | Never | Never |
 * | Group | Always | Unmetered only | Never | Never |
 *
 * Those are the [DEFAULTS]. The 10 MiB of a direct image is a bound of its own, outside the
 * settings: a direct image larger than that never downloads on its own, whatever its rule.
 */
data class AutoDownloadSettings(
    val direct: Map<AttachmentKind, AutoDownloadRule>,
    val group: Map<AttachmentKind, AutoDownloadRule>,
) {
    /** The rule for [kind] in a conversation of [type]: its default when the settings name none, never in a whistle thread, and always in the note to self, whose attachments reach only the account's own devices. */
    fun rule(type: ConversationType, kind: AttachmentKind): AutoDownloadRule = when (type) {
        ConversationType.DIRECT -> direct[kind] ?: DEFAULT_DIRECT.getValue(kind)
        ConversationType.GROUP -> group[kind] ?: DEFAULT_GROUP.getValue(kind)
        ConversationType.NOTE_TO_SELF -> AutoDownloadRule.ALWAYS
        ConversationType.WHISTLE -> AutoDownloadRule.NEVER
    }

    companion object {
        private val DEFAULT_DIRECT = mapOf(
            AttachmentKind.VOICE to AutoDownloadRule.ALWAYS,
            AttachmentKind.IMAGE to AutoDownloadRule.ALWAYS,
            AttachmentKind.VIDEO to AutoDownloadRule.NEVER,
            AttachmentKind.FILE to AutoDownloadRule.NEVER,
        )

        private val DEFAULT_GROUP = mapOf(
            AttachmentKind.VOICE to AutoDownloadRule.ALWAYS,
            AttachmentKind.IMAGE to AutoDownloadRule.UNMETERED_ONLY,
            AttachmentKind.VIDEO to AutoDownloadRule.NEVER,
            AttachmentKind.FILE to AutoDownloadRule.NEVER,
        )

        /** The defaults of the attachments protocol. */
        val DEFAULTS = AutoDownloadSettings(direct = DEFAULT_DIRECT, group = DEFAULT_GROUP)

        /** The largest direct image that downloads on its own, 10 MiB of `padded_size`. */
        const val DIRECT_IMAGE_MAX_BYTES = 10L * 1024 * 1024
    }
}
