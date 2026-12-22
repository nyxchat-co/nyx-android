package com.nyx.nyxchat.data.local.preferences

import com.nyx.nyxchat.domain.chat.EmojiUse
import com.nyx.nyxchat.domain.chat.ReactionFrecency
import com.nyx.nyxchat.domain.chat.ReactionUsageStore
import com.nyx.nyxchat.domain.control.EmojiRules
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The reaction counts, a JSON array of `{emoji, score, updatedAtMs}` under [KEY] of the encrypted
 * [preferences]. They are read from there each time, so clearing the preferences clears them. A
 * value that is not ours, or an emoji [EmojiRules] does not take, is skipped.
 */
internal class ReactionUsageStorage(private val preferences: KeyValueStore) : ReactionUsageStore {

    override fun load(): List<EmojiUse> {
        val raw = preferences.getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { parse(array.optJSONObject(it)) }.take(ReactionFrecency.MAX_ENTRIES)
        } catch (e: JSONException) {
            emptyList()
        }
    }

    override fun save(uses: List<EmojiUse>) {
        val array = JSONArray()
        uses.forEach { array.put(JSONObject().put("emoji", it.emoji).put("score", it.score).put("updatedAtMs", it.at)) }
        preferences.edit().putString(KEY, array.toString()).apply()
    }

    private fun parse(item: JSONObject?): EmojiUse? {
        item ?: return null
        val emoji = item.optString("emoji").takeIf(EmojiRules::isValid) ?: return null
        val score = item.optDouble("score", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: return null
        val at = item.optLong("updatedAtMs", -1L).takeIf { it >= 0L } ?: return null
        return EmojiUse(emoji, score, at)
    }

    companion object {
        const val KEY = "reaction_usage"
    }
}
