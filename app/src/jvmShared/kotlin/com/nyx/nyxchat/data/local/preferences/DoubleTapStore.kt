package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.domain.chat.ReactionRules
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.model.DoubleTapKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a double tap on a bubble does, kept in [preferences]: the action by its name under [KEY_KIND]
 * and the emoji under [KEY_EMOJI]. A missing or unknown action reads as [DoubleTapChoice.DEFAULT]'s,
 * and an emoji outside [ReactionRules.QUICK_EMOJI] as the heart.
 */
internal class DoubleTapStore(private val preferences: KeyValueStore) {
    private val _choice = MutableStateFlow(read())
    val choice: StateFlow<DoubleTapChoice> = _choice.asStateFlow()

    fun save(choice: DoubleTapChoice) {
        preferences.edit().putString(KEY_KIND, choice.kind.name).putString(KEY_EMOJI, choice.emoji).apply()
        _choice.value = choice
    }

    /** The stored choice was removed (the preferences were cleared). */
    fun reset() {
        _choice.value = DoubleTapChoice.DEFAULT
    }

    private fun read(): DoubleTapChoice = DoubleTapChoice(
        kind = DoubleTapKind.fromName(preferences.getString(KEY_KIND, null)) ?: DoubleTapChoice.DEFAULT.kind,
        emoji = preferences.getString(KEY_EMOJI, null)?.takeIf { it in ReactionRules.QUICK_EMOJI } ?: DoubleTapChoice.DEFAULT.emoji,
    )

    companion object {
        const val KEY_KIND = "double_tap_kind"
        const val KEY_EMOJI = "double_tap_emoji"
    }
}
