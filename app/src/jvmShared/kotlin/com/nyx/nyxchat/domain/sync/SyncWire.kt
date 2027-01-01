package com.nyx.nyxchat.domain.sync

import com.nyx.nyxchat.domain.control.ProfileCodec
import com.nyx.nyxchat.domain.model.LinkPreviewCodec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Base64

/**
 * One item of a `navia/1.0/sync` body (protocol 7.7). The items an app applies itself are typed; the
 * ones that belong to linking, calls and payments keep their JSON in [Other] for the code that owns
 * them. Every item is idempotent.
 */
sealed interface SyncItem {
    val t: String

    /**
     * A message of ours, as the inner message that went to the peer, after its first ACK. [sentAt] is when it left the device
     * that names it, unix milliseconds, from which a disappearing timer runs; null from an app before 1.0.3 and for a frame with none.
     */
    class Sent(val conv: String, val inner: String, val sentAt: Long? = null) : SyncItem {
        override val t get() = SENT
        override fun toString() = "Sent([REDACTED])"
    }

    /** A message a stale sender did not fan out, relayed by the main device. */
    class Recv(val conv: String, val from: String, val receivedAt: Long, val inner: String) : SyncItem {
        override val t get() = RECV
        override fun toString() = "Recv([REDACTED])"
    }

    /** [ids] are the wire ids of the messages just read, the newest last; null from an app that does not name them. */
    class Read(val conv: String, val until: Long, val ids: List<String>? = emptyList()) : SyncItem {
        override val t get() = READ
        override fun toString() = "Read(until=$until, ids=${ids?.size})"
    }

    /** Mute, pin, archive, block and nickname of one chat; the highest [rev] wins. */
    class Conv(
        val conv: String,
        val rev: Long,
        val muteUntil: Long,
        val pinned: Boolean,
        val archived: Boolean,
        val blocked: Boolean,
        val nickname: String?,
        /** False when our picture was switched off for this contact. A sync item never switches it on. */
        val shareAvatar: Boolean? = null,
        /** Set when the chat was just marked unread by hand, or the mark taken off. */
        val unread: Boolean? = null,
    ) : SyncItem {
        override val t get() = CONV
        override fun toString() = "Conv(rev=$rev)"
    }

    class LocalDelete(val conv: String, val ids: List<String>) : SyncItem {
        override val t get() = LOCAL_DELETE
        override fun toString() = "LocalDelete(ids=${ids.size})"
    }

    /**
     * [nameRev] is the profile revision of [name], which an app before 1.0.3 does not send. [holdsUnmoved], which only a main device
     * says: it keeps the report of a linked device for a chat it has not moved to a mailbox yet, until it has.
     */
    class Settings(val rev: Long, val name: String?, val level: String?, val nameRev: Long? = null, val holdsUnmoved: Boolean = false) : SyncItem {
        override val t get() = SETTINGS
        override fun toString() = "Settings(rev=$rev)"
    }

    /**
     * The account's own profile picture ([conv] null), or the one the person chose for the contact of [conv]. No [jpeg]
     * removes it.
     */
    class Picture(val conv: String?, val rev: Long, val jpeg: ByteArray?) : SyncItem {
        override val t get() = PICTURE
        override fun toString() = "Picture(rev=$rev)"
    }

    /** An item of linking, calls or payments: its kind and its JSON as it travelled. */
    class Other(override val t: String, val json: String) : SyncItem {
        override fun toString() = "Other(t=$t)"
    }

    companion object {
        const val SENT = "sent"
        const val RECV = "recv"
        const val READ = "read"
        const val CONV = "conv"
        const val LOCAL_DELETE = "local-delete"
        const val SETTINGS = "settings"
        const val PICTURE = "picture"
    }
}

/** Who may send a kind of item (protocol 7.7, "Who may send what"). */
object SyncRules {

    /** Only the main device sends these. */
    val MAIN_ONLY: Set<String> = setOf("lists", "snapshot", "tokens", "ring", "answer", SyncItem.RECV, "unlink", "account-delete", "closings-want")

    /** Only a linked device sends these, and only to the main device. */
    val LINKED_ONLY: Set<String> = setOf("device-keys", "ask", "left", "closings")

    /** Either device sends these. */
    val EITHER: Set<String> = setOf(SyncItem.SENT, SyncItem.READ, SyncItem.CONV, SyncItem.LOCAL_DELETE, SyncItem.SETTINGS, SyncItem.PICTURE, "contact")

    val KINDS: Set<String> = MAIN_ONLY + LINKED_ONLY + EITHER

    /** Whether the device at one end of a link pair may send [t] to the device at the other, given which of the two is the main one. */
    fun mayTravel(t: String, senderIsMain: Boolean, receiverIsMain: Boolean): Boolean = when (t) {
        in MAIN_ONLY -> senderIsMain
        in LINKED_ONLY -> !senderIsMain && receiverIsMain
        in EITHER -> true
        else -> false
    }
}

/** The `navia/1.0/sync` body: its type and the encoding and parsing of its items. */
object SyncWire {

    const val TYPE = "https://didcomm.org/navia/1.0/sync"

    /** Items a receiver reads of one body. */
    const val MAX_ITEMS = 256

    /** Message ids one `local-delete` or `read` item names. */
    const val MAX_IDS = 500

    /** What one `read` item takes as JSON: one that waits long at Maximum still leaves in a frame with others. */
    const val MAX_READ_BYTES = 24 * 1024

    /** The longest nickname or name an item carries, in characters. */
    private const val MAX_TEXT = 256

    private const val FIELD_ITEMS = "items"

    private const val MAX_PICTURE_BASE64 = (ProfileCodec.MAX_AVATAR_BYTES + 2) / 3 * 4

    fun body(items: List<SyncItem>): JSONObject = JSONObject().put(FIELD_ITEMS, JSONArray().apply { items.forEach { put(encode(it)) } })

    /** Whether [item] has a member that no app before 1.0.3 writes, the `ids` of a `read` or the `sent_at` of a `sent`. */
    fun isOf103(item: SyncItem): Boolean = item is SyncItem.Read && item.ids != null || item is SyncItem.Sent && item.sentAt != null

    /** A `read` naming the newest of [wireIds], the newest last, that it has room for: a peer chooses its ids, and they can be longer than ours. */
    fun read(conv: String, until: Long, wireIds: List<String>): SyncItem.Read {
        var room = MAX_READ_BYTES - bytesOf(SyncItem.Read(conv, until))
        val named = wireIds.distinct().takeLast(MAX_IDS).takeLastWhile { id ->
            room -= JSONObject.quote(id).toByteArray().size + 1
            room >= 0
        }
        return SyncItem.Read(conv, until, named)
    }

    private fun bytesOf(item: SyncItem): Int = encode(item).toString().toByteArray().size

    /** The DIDComm type of the inner message a `sent` item carries; null for any other item or an unreadable one. */
    fun typeOf(item: SyncItem): String? = (item as? SyncItem.Sent)?.let { runCatching { JSONObject(it.inner).optString("type") }.getOrNull() }?.takeIf { it.isNotEmpty() }

    fun encode(item: SyncItem): JSONObject = when (item) {
        is SyncItem.Sent -> JSONObject().put("t", item.t).put("conv", item.conv).put("inner", JSONObject(item.inner)).putOpt("sent_at", item.sentAt)
        is SyncItem.Recv -> JSONObject().put("t", item.t).put("conv", item.conv).put("from", item.from).put("received_at", item.receivedAt).put("inner", JSONObject(item.inner))
        is SyncItem.Read -> JSONObject().put("t", item.t).put("conv", item.conv).put("until", item.until)
            .apply { item.ids?.let { put("ids", JSONArray(it)) } }
        is SyncItem.Conv -> JSONObject().put("t", item.t).put("conv", item.conv).put("rev", item.rev)
            .put("mute_until", item.muteUntil).put("pinned", item.pinned).put("archived", item.archived).put("blocked", item.blocked)
            .apply { if (item.nickname != null) put("nickname", item.nickname) }
            .putOpt("share_avatar", item.shareAvatar)
            .putOpt("unread", item.unread)
        is SyncItem.LocalDelete -> JSONObject().put("t", item.t).put("conv", item.conv).put("ids", JSONArray(item.ids))
        is SyncItem.Settings -> JSONObject().put("t", item.t).put("rev", item.rev)
            .apply { item.name?.let { put("name", it) } }
            .apply { item.nameRev?.takeIf { item.name != null }?.let { put("name_rev", it) } }
            .apply { item.level?.let { put("level", it) } }
            .apply { if (item.holdsUnmoved) put("holds_unmoved", true) }
        is SyncItem.Picture -> JSONObject().put("t", item.t).putOpt("conv", item.conv).put("rev", item.rev)
            .putOpt("jpeg", item.jpeg?.let { Base64.getEncoder().encodeToString(it) })
        is SyncItem.Other -> JSONObject(item.json)
    }

    /** The items of [body], with every unreadable or unknown one left out; empty for a body that is not one. */
    fun parse(body: Any?): List<SyncItem> {
        val array = (body as? JSONObject)?.optJSONArray(FIELD_ITEMS) ?: return emptyList()
        return (0 until minOf(array.length(), MAX_ITEMS)).mapNotNull { index -> (array.opt(index) as? JSONObject)?.let(::decode) }
    }

    /** The item [json] writes, as one the outbox queued; null when it is none. */
    fun parseItem(json: String): SyncItem? = try {
        decode(JSONObject(json))
    } catch (e: JSONException) {
        null
    }

    private fun decode(json: JSONObject): SyncItem? = try {
        when (val t = json.opt("t") as? String) {
            SyncItem.SENT -> SyncItem.Sent(text(json, "conv"), obj(json, "inner"), (json.opt("sent_at") as? Number)?.toLong()?.takeIf { it > 0 })
            SyncItem.RECV -> SyncItem.Recv(text(json, "conv"), text(json, "from"), long(json, "received_at"), obj(json, "inner"))
            SyncItem.READ -> readItem(json)
            SyncItem.CONV -> SyncItem.Conv(
                conv = text(json, "conv"),
                rev = long(json, "rev"),
                muteUntil = long(json, "mute_until"),
                pinned = bool(json, "pinned"),
                archived = bool(json, "archived"),
                blocked = bool(json, "blocked"),
                nickname = cut(json.opt("nickname")),
                shareAvatar = json.opt("share_avatar") as? Boolean,
                unread = json.opt("unread") as? Boolean,
            )
            SyncItem.LOCAL_DELETE -> SyncItem.LocalDelete(text(json, "conv"), ids(json.opt("ids")))
            SyncItem.SETTINGS -> SyncItem.Settings(
                rev = long(json, "rev"),
                name = cut(json.opt("name")),
                level = (json.opt("level") as? String)?.takeIf { it.isNotEmpty() },
                nameRev = (json.opt("name_rev") as? Number)?.toLong()?.takeIf { it >= 0 },
                holdsUnmoved = json.opt("holds_unmoved") == true,
            )
            SyncItem.PICTURE -> SyncItem.Picture(
                // A `conv` that names no chat must not read as the account's own picture
                conv = if (json.has("conv")) text(json, "conv") else null,
                rev = long(json, "rev"),
                jpeg = picture(json.opt("jpeg")),
            )
            null -> null
            else -> if (t in SyncRules.KINDS) SyncItem.Other(t, json.toString()) else null
        }
    } catch (e: JSONException) {
        null
    }

    /** Ids that are no list, or more than an item may hold, count as not named: the read still stands up to its time. */
    private fun readItem(json: JSONObject): SyncItem.Read {
        val named = (json.opt("ids") as? JSONArray)?.takeIf { it.length() <= MAX_IDS }?.let(::ids)
        val read = SyncItem.Read(text(json, "conv"), long(json, "until"), named)
        return if (named == null || bytesOf(read) <= MAX_READ_BYTES) read else SyncItem.Read(read.conv, read.until, null)
    }

    private fun text(json: JSONObject, key: String): String = (json.opt(key) as? String)?.takeIf { it.isNotBlank() } ?: throw JSONException(key)

    private fun long(json: JSONObject, key: String): Long = (json.opt(key) as? Number)?.toLong()?.takeIf { it >= 0 } ?: throw JSONException(key)

    private fun bool(json: JSONObject, key: String): Boolean = json.opt(key) as? Boolean ?: throw JSONException(key)

    private fun obj(json: JSONObject, key: String): String = (json.opt(key) as? JSONObject)?.toString() ?: throw JSONException(key)

    /** The picture [value] holds, null when there is none; one that is too large or no JPEG refuses its item. */
    private fun picture(value: Any?): ByteArray? {
        if (value == null || value === JSONObject.NULL) return null
        // Measured before decoding, so a huge string costs no allocation
        val encoded = (value as? String)?.takeIf { it.length <= MAX_PICTURE_BASE64 } ?: throw JSONException("jpeg")
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (e: IllegalArgumentException) {
            throw JSONException("jpeg")
        }
        return bytes.takeIf { it.size <= ProfileCodec.MAX_AVATAR_BYTES && LinkPreviewCodec.looksLikeJpeg(it) } ?: throw JSONException("jpeg")
    }

    /** [value] cut to [MAX_TEXT] characters; null when it is no text or has none. */
    private fun cut(value: Any?): String? = (value as? String)?.takeIf { it.isNotEmpty() }?.take(MAX_TEXT)

    /** The first [MAX_IDS] ids of [value], the ones that are no text left out: a longer list is cut on the way in, not refused. */
    private fun ids(value: Any?): List<String> {
        val array = value as? JSONArray ?: throw JSONException("ids")
        return (0 until minOf(array.length(), MAX_IDS)).mapNotNull { (array.opt(it) as? String)?.takeIf { id -> id.isNotBlank() } }
    }
}
