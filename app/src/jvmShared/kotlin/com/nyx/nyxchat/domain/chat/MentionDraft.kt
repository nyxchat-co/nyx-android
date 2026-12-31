package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.Mention
import com.nyx.nyxchat.domain.model.MentionsCodec

/** A member picked from the mention list: [name] is what `@name` reads in the text, [did] the member's group DID. */
data class MentionPick(val did: String, val name: String) {
    // A name and a DID of a private group
    override fun toString(): String = "MentionPick(redacted)"
}

/**
 * The composer's side of `@mentions`: where an `@` is being typed, which members it offers, and
 * which `@Name` of the finished text are mentions.
 *
 * The text is the source of truth. A pick only says whose `@Name` a name is; the offsets are found
 * in the text that is sent, so editing around a mention, or trimming the draft, cannot leave one
 * pointing at the wrong place.
 */
object MentionDraft {

    /** An `@` being typed: its offset [start] in the field, and what was typed after it up to the cursor. */
    data class Query(val start: Int, val text: String)

    private const val MAX_QUERY_LENGTH = 64

    /**
     * The `@` the cursor sits in the word of, or null. The `@` starts the text or follows white
     * space, so an address never opens the list, and the text after it does not start with white
     * space or cross a line. An `@` that starts a name in [pickedNames] and has the cursor past that
     * name and the space the pick adds is a finished mention, not a query.
     */
    fun queryAt(text: CharSequence, cursor: Int, pickedNames: Collection<String> = emptyList()): Query? {
        if (cursor !in 1..text.length) return null
        val floor = maxOf(0, cursor - MAX_QUERY_LENGTH - 1)
        for (i in cursor - 1 downTo floor) {
            val c = text[i]
            if (c == '\n') return null
            if (c != '@') continue
            if (i > 0 && !text[i - 1].isWhitespace()) return null
            val typed = text.subSequence(i + 1, cursor).toString()
            if (pickedNames.any { typed.startsWith("$it ") }) return null
            return if (typed.firstOrNull()?.isWhitespace() == true) null else Query(i, typed)
        }
        return null
    }

    /** Whether the member called [name] is offered for [typed]: [typed] starts the name or one of its words. */
    fun matches(name: String, typed: String): Boolean = name.startsWith(typed, ignoreCase = true) || name.contains(" $typed", ignoreCase = true)

    /** The members offered for [typed], by their name in the group or their nickname. */
    fun matching(members: List<GroupMember>, typed: String): List<GroupMember> = members.filter { member ->
        matches(member.name, typed) || member.nickname?.let { matches(it, typed) } == true
    }

    /**
     * The mentions in [text], the text that is sent: every `@` + a picked name, at the start or after
     * a character that is not a letter or digit, and followed by the end or one that is not. The
     * longest name wins; two members with one name are given out in pick order. The first
     * [MentionsCodec.MAX_MENTIONS] count; the rest stay plain text.
     */
    fun resolve(text: String, picks: List<MentionPick>): List<Mention> {
        val named = picks.filter { it.name.isNotBlank() }.sortedByDescending { it.name.length }
        if (named.isEmpty()) return emptyList()
        val used = HashSet<MentionPick>()
        val found = ArrayList<Mention>()
        var i = text.indexOf('@')
        while (i >= 0 && found.size < MentionsCodec.MAX_MENTIONS) {
            val after = i + 1
            val longest = named.firstOrNull { startsMention(text, i, it.name) }?.name
            val pick = longest?.let { name -> named.filter { it.name == name }.let { same -> same.firstOrNull { it !in used } ?: same.first() } }
            if (pick == null) {
                i = text.indexOf('@', after)
                continue
            }
            used += pick
            found += Mention(i, 1 + pick.name.length, pick.did)
            i = text.indexOf('@', after + pick.name.length)
        }
        return MentionsCodec.checked(found, text)
    }

    private fun startsMention(text: String, at: Int, name: String): Boolean {
        if (at > 0 && text[at - 1].isLetterOrDigit()) return false
        if (!text.startsWith(name, at + 1)) return false
        val end = at + 1 + name.length
        return end >= text.length || !text[end].isLetterOrDigit()
    }
}
