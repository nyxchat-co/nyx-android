package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadRule
import com.nyx.nyxchat.domain.attachment.model.AutoDownloadSettings
import com.nyx.nyxchat.domain.attachment.repository.AutoDownloadSettingsRepository
import com.nyx.nyxchat.domain.model.ConversationType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The auto-download settings (`docs/protocols/attachments.md`, "On the device") in [AutoDownloadPreferences]: one key per cell,
 * holding the rule's name. A cell never set, or holding a value this build does not know, reads as
 * its default; nothing is stored for a whistle thread.
 */
@Singleton
class AutoDownloadSettingsRepositoryImpl @Inject constructor(
    private val preferences: AutoDownloadPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AutoDownloadSettingsRepository {

    override suspend fun settings(): AutoDownloadSettings = withContext(ioDispatcher) {
        AutoDownloadSettings(direct = stored(ConversationType.DIRECT), group = stored(ConversationType.GROUP))
    }

    override suspend fun setRule(type: ConversationType, kind: AttachmentKind, rule: AutoDownloadRule): Boolean {
        if (type == ConversationType.WHISTLE || type == ConversationType.NOTE_TO_SELF) return false
        withContext(ioDispatcher) { preferences.putString(key(type, kind), rule.name) }
        return true
    }

    private fun stored(type: ConversationType): Map<AttachmentKind, AutoDownloadRule> = AttachmentKind.entries.associateWith { kind ->
        val value = preferences.getString(key(type, kind))
        AutoDownloadRule.entries.firstOrNull { it.name == value } ?: AutoDownloadSettings.DEFAULTS.rule(type, kind)
    }

    private fun key(type: ConversationType, kind: AttachmentKind): String = "$KEY_PREFIX${type.name.lowercase()}_${kind.name.lowercase()}"

    private companion object {
        const val KEY_PREFIX = "auto_download_rule_"
    }
}
