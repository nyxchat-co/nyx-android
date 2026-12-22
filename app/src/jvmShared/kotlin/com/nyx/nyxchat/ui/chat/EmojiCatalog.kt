package com.nyx.nyxchat.ui.chat

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.EmojiRules
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.readAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** One emoji of the full picker with its five skin-tone variants, which are empty when it has none. */
internal data class EmojiEntry(val base: String, val variants: List<String>)

/** The groups of `emoji.json`, in the order the picker lists them. */
internal enum class EmojiGroup(val jsonName: String, @StringRes val title: Int, val icon: String) {
    Recent("", R.string.emoji_group_recent, "🕒"),
    Smileys("Smileys & Emotion", R.string.emoji_group_smileys, "😀"),
    People("People & Body", R.string.emoji_group_people, "👋"),
    Animals("Animals & Nature", R.string.emoji_group_animals, "🐵"),
    Food("Food & Drink", R.string.emoji_group_food, "🍇"),
    Travel("Travel & Places", R.string.emoji_group_travel, "🌍"),
    Activities("Activities", R.string.emoji_group_activities, "🎃"),
    Objects("Objects", R.string.emoji_group_objects, "👓"),
    Symbols("Symbols", R.string.emoji_group_symbols, "🏧"),
    Flags("Flags", R.string.emoji_group_flags, "🏁"),
}

internal data class EmojiSection(val group: EmojiGroup, val entries: List<EmojiEntry>)

/** The emoji of the full picker, read once from the assets: what the wire rules refuse or this device cannot draw is left out. */
internal object EmojiCatalog {

    private val lock = Mutex()

    @Volatile
    private var cached: List<EmojiSection>? = null

    suspend fun load(context: PlatformContext): List<EmojiSection> {
        cached?.let { return it }
        return lock.withLock {
            cached ?: withContext(Dispatchers.Default) { read(context) }.also { cached = it }
        }
    }

    private fun read(context: PlatformContext): List<EmojiSection> {
        val groups = JSONObject(readAsset(context, "emoji.json")).getJSONArray("groups")
        val hasGlyph = emojiGlyphCheck()
        return buildList {
            for (index in 0 until groups.length()) {
                val json = groups.getJSONObject(index)
                val group = EmojiGroup.entries.firstOrNull { it.jsonName == json.getString("name") && it != EmojiGroup.Recent } ?: continue
                val packed = json.getJSONArray("emoji")
                val entries = (0 until packed.length()).mapNotNull { entry(packed.getString(it), hasGlyph) }
                if (entries.isNotEmpty()) add(EmojiSection(group, entries))
            }
        }
    }

    private fun entry(packed: String, hasGlyph: (String) -> Boolean): EmojiEntry? {
        val parts = packed.split('|')
        val base = parts.first()
        if (!EmojiRules.isValid(base) || !hasGlyph(base)) return null
        return EmojiEntry(base, parts.drop(1).filter(EmojiRules::isValid))
    }
}
