package com.nyx.nyxchat.domain.attachment.repository

import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadSettings
import com.nyx.nyxchat.domain.model.ConversationType

/**
 * The auto-download settings (`docs/protocols/attachments.md`, "On the device"), kept on the device: each kind of item, in
 * direct conversations and in groups, can be set to Always, Unmetered only or Never. The automatic
 * downloads read them for each item they decide; no screen sets them yet.
 */
interface AutoDownloadSettingsRepository {
    /** The settings as stored, with the default of the attachments protocol for every cell never set. */
    suspend fun settings(): AutoDownloadSettings

    /**
     * Sets [kind] in conversations of [type] to [rule].
     *
     * @return false, storing nothing, for a whistle thread, which has no setting
     */
    suspend fun setRule(type: ConversationType, kind: AttachmentKind, rule: AutoDownloadRule): Boolean
}
