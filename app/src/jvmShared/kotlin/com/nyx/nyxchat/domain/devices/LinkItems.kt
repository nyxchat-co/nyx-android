package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The `link`, `link-accept` and `link-refused` frames, the first ones on a link pair (protocol 7.6, "Link code"). */
object LinkFrames {

    const val TYPE_LINK = "https://didcomm.org/navia/1.0/link"
    const val TYPE_ACCEPT = "https://didcomm.org/navia/1.0/link-accept"
    const val TYPE_REFUSED = "https://didcomm.org/navia/1.0/link-refused"

    /** The longest device name a frame carries, in characters. */
    const val MAX_NAME = 64

    class Link(val nonce: String, val name: String) {
        override fun toString() = "Link([REDACTED])"
    }

    /** [closings] says the new device gives the closings of its DIDs, which an app before 1.0.3 does not say. */
    class Accept(val nonce: String, val name: String, val platform: String, val closings: Boolean = false) {
        override fun toString() = "Accept([REDACTED])"
    }

    /** The main device will not link the device that showed the code with [nonce]; the reason is all the frame says. */
    class Refused(val nonce: String, val reason: LinkRefusal) {
        override fun toString() = "Refused(reason=$reason)"
    }

    fun linkBody(nonce: String, name: String): JSONObject = JSONObject().put("nonce", nonce).put("name", name.take(MAX_NAME))

    fun acceptBody(nonce: String, name: String, platform: String): JSONObject = linkBody(nonce, name).put("platform", platform).put("closings", true)

    fun refusedBody(nonce: String, reason: LinkRefusal): JSONObject = JSONObject().put("nonce", nonce).put("reason", reason.name)

    fun parseLink(body: JSONObject?): Link? {
        val nonce = body?.optString("nonce")?.takeIf { it.isNotBlank() } ?: return null
        return Link(nonce, body.optString("name").take(MAX_NAME))
    }

    fun parseAccept(body: JSONObject?): Accept? {
        val link = parseLink(body) ?: return null
        val platform = body?.optString("platform")?.takeIf { it.isNotBlank() } ?: return null
        return Accept(link.nonce, link.name, platform.take(MAX_NAME), closings = body.opt("closings") == true)
    }

    fun parseRefused(body: JSONObject?): Refused? {
        val nonce = body?.optString("nonce")?.takeIf { it.isNotBlank() } ?: return null
        val reason = LinkRefusal.entries.firstOrNull { it.name == body.optString("reason") } ?: return null
        return Refused(nonce, reason)
    }
}

/** A piece of the archive the main device sends a new device, in order ([seq] from 0, [last] on the final one). */
class SnapshotChunk(val id: String, val seq: Int, val last: Boolean, val data: ByteArray) {
    override fun toString() = "SnapshotChunk(seq=$seq, last=$last)"
}

/** A bundle of the device [owner], for the peer root [peer] to start a session to it from. */
class DeviceKeyBundle(val owner: String, val peer: String, val otk: ByteArray, val kem: ByteArray, val caps: Int) {
    override fun toString() = "DeviceKeyBundle([REDACTED])"
}

/**
 * What a linked device tells the main device of the DID it minted under our [root]: the DID, its identity key, the bundles peers
 * start a session from and [close], the closing of the DID (protocol 5.15), which an app before 1.0.3 does not send. [mailbox]
 * says the DID is one: a main device at Maximum keeps the report of no other for a root it has yet to move.
 */
class DeviceKeys(val root: String, val did: String, val ik: ByteArray, val bundles: List<DeviceKeyBundle>, val close: ByteArray? = null, val mailbox: Boolean = false) {
    override fun toString() = "DeviceKeys([REDACTED])"
}

/**
 * The closings a linked device gives the main device (protocol 7.7): of its account DID, of its link DID of the pair and, in
 * [rows], of DIDs it minted under our roots. One that is no bytes is left out.
 */
class DidClosings(val account: ByteArray?, val link: ByteArray?, val rows: List<ByteArray>) {
    override fun toString() = "DidClosings(rows=${rows.size})"
}

/** The signed list of one of our roots, as the main device signed it. */
class OwnList(val root: String, val blob: ByteArray) {
    override fun toString() = "OwnList([REDACTED])"
}

/** A spare the main device holds from the peer root [peer] for our [root], with the identity key it pinned for it. */
class SpareHandOver(val root: String, val peer: String, val ik: ByteArray, val otk: ByteArray, val kem: ByteArray, val caps: Int) {
    override fun toString() = "SpareHandOver([REDACTED])"
}

class OwnLists(val lists: List<OwnList>, val spares: List<SpareHandOver>) {
    override fun toString() = "OwnLists(lists=${lists.size}, spares=${spares.size})"
}

/** A chat made after linking, as `contact` carries it: the chat, its kind, its name and the rows of the tables it lives in, one rows record each. */
class ContactRow(val conv: String, val kind: String, val name: String, val data: List<String>) {
    override fun toString() = "ContactRow(kind=$kind)"
}

class Ask(val id: String, val op: String, val args: JSONObject) {
    override fun toString() = "Ask(op=$op)"
}

class Answer(val id: String, val ok: Boolean, val result: JSONObject) {
    override fun toString() = "Answer(ok=$ok)"
}

/**
 * The bodies of the `sync` items that belong to linking (protocol 7.7): `snapshot`, `device-keys`,
 * `lists`, `ask` and `answer`. Each is written as a [SyncItem.Other] and read back from one; anything
 * that is not exactly the shape is null and dropped.
 */
/** A call ring token (`call_token(own root, callee)`) that the main device hands to a linked one. */
class RingToken(val callee: String, val token: ByteArray) {
    override fun toString() = "RingToken([REDACTED])"

    companion object {
        const val BYTES = 32
    }
}

object LinkItems {

    const val SNAPSHOT = "snapshot"
    const val DEVICE_KEYS = "device-keys"
    const val LISTS = "lists"
    const val ASK = "ask"
    const val ANSWER = "answer"
    const val UNLINK = "unlink"
    const val ACCOUNT_DELETE = "account-delete"
    const val LEFT = "left"
    const val TOKENS = "tokens"
    const val RING = "ring"
    const val CONTACT = "contact"
    const val CLOSINGS_WANT = "closings-want"
    const val CLOSINGS = "closings"

    /** The member of a `device-keys` item that carries the closing of its DID. */
    private const val CLOSE = "close"

    /** The most rows one `closings` item holds; a device with more sends more items. */
    const val MAX_CLOSINGS = 64

    /** The longest closing read, in base64url characters: one of a DID of 1000 bytes has 1428. */
    private const val MAX_CLOSING_CHARS = 1500
    const val KIND_DIRECT = "direct"
    const val KIND_GROUP = "group"

    /** The most chats one `contact` item holds, and the most rows records one chat has. */
    private const val MAX_CONTACT_ROWS = 16
    private const val MAX_CONTACT_RECORDS = 8

    /** The operations a linked device may ask the main device for. */
    const val OP_SHOW_CODE = "show-code"
    const val OP_TAKE_CODE = "take-code"
    const val OP_CREATE_GROUP = "create-group"
    const val OP_ACCEPT_GROUP = "accept-group"

    /** Invites contacts into a group that exists. An older main device answers `unsupported`. */
    const val OP_INVITE_GROUP = "invite-group"

    /** Not in the fixed table of protocol 7.7: the history transfer after a link, answered with the QR text of a LAN transfer in link mode. An older main device answers `unsupported`. */
    const val OP_HISTORY = "history"

    /**
     * `{conv}`: sends the peers of that chat the signed list they are still owed, so a linked device can write or call there. An older
     * main device answers `unsupported`.
     */
    const val OP_ANNOUNCE = "announce"

    /** Bytes of the archive in one chunk: 32 KiB, which crosses three base64 layers and stays far from the onion limit (protocol 7.7). */
    const val CHUNK_BYTES = 32 * 1024

    /** The most bundles one `device-keys` item holds; a group of more members sends several. */
    const val MAX_BUNDLES = 8

    /** What every `device-keys` item is filled to; one of [MAX_BUNDLES] bundles is shorter. */
    const val FULL_REPORT_BYTES = 32 * 1024

    /** What `,"pad":""` adds around the filling. */
    private const val PAD_OVERHEAD = 9

    private const val MAX_ID = 64
    private const val MAX_CHUNKS = 4096
    private const val MAX_DID = 2048

    fun snapshot(chunk: SnapshotChunk): SyncItem.Other = other(
        JSONObject().put("t", SNAPSHOT).put("id", chunk.id).put("seq", chunk.seq).put("last", chunk.last).put("data", Base64Url.encode(chunk.data)),
    )

    fun parseSnapshot(item: SyncItem.Other): SnapshotChunk? = parse(item, SNAPSHOT) { json ->
        val id = json.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return@parse null
        val seq = (json.opt("seq") as? Int)?.takeIf { it in 0 until MAX_CHUNKS } ?: return@parse null
        val last = json.opt("last") as? Boolean ?: return@parse null
        val data = Base64Url.decode(json.optString("data")) ?: return@parse null
        SnapshotChunk(id, seq, last, data)
    }

    fun deviceKeys(keys: DeviceKeys): SyncItem.Other = other(
        JSONObject().put("t", DEVICE_KEYS).put("root", keys.root).put("did", keys.did).put("ik", Base64Url.encode(keys.ik))
            .put(
                "bundles",
                JSONArray().apply {
                    keys.bundles.forEach {
                        put(
                            JSONObject().put("owner", it.owner).put("peer", it.peer).put("otk", Base64Url.encode(it.otk))
                                .put("kem", Base64Url.encode(it.kem)).put("caps", it.caps),
                        )
                    }
                },
            )
            .putOpt(CLOSE, keys.close?.let(Base64Url::encode)).apply { if (keys.mailbox) put("mailbox", true) },
    )

    /** [report], a `device-keys` item, with the closing of its DID. */
    fun withClosing(report: JSONObject, closing: ByteArray): JSONObject = report.put(CLOSE, Base64Url.encode(closing))

    /**
     * [item], a `device-keys` item, filled with a member `pad` until its JSON is [FULL_REPORT_BYTES] long, so that its size does not say how
     * large the group it reports is. A receiver reads only the members it knows.
     */
    fun filled(item: JSONObject): JSONObject {
        val room = FULL_REPORT_BYTES - item.toString().encodeToByteArray().size - PAD_OVERHEAD
        return if (room > 0) item.put("pad", "0".repeat(room)) else item
    }

    fun parseDeviceKeys(item: SyncItem.Other): DeviceKeys? = parse(item, DEVICE_KEYS) { json ->
        val root = json.optString("root").takeIf { it.startsWith("did:") } ?: return@parse null
        val did = json.optString("did").takeIf { it.startsWith("did:") } ?: return@parse null
        val ik = Base64Url.decode(json.optString("ik"), PeerBundle.KEY_BYTES) ?: return@parse null
        val array = json.optJSONArray("bundles") ?: JSONArray()
        if (array.length() > MAX_BUNDLES) return@parse null
        val bundles = (0 until array.length()).map { index ->
            val entry = array.optJSONObject(index) ?: return@parse null
            DeviceKeyBundle(
                owner = entry.optString("owner").takeIf { it == did } ?: return@parse null,
                peer = entry.optString("peer").takeIf { it.startsWith("did:") } ?: return@parse null,
                otk = Base64Url.decode(entry.optString("otk"), PeerBundle.KEY_BYTES) ?: return@parse null,
                kem = Base64Url.decode(entry.optString("kem"), PeerBundle.KEM_BYTES) ?: return@parse null,
                caps = (entry.opt("caps") as? Int)?.takeIf { it in 0..PeerBundle.MAX_CAPS } ?: return@parse null,
            )
        }
        DeviceKeys(root, did, ik, bundles, closingOf(json.opt(CLOSE)), mailbox = json.opt("mailbox") == true)
    }

    fun closings(value: DidClosings): SyncItem.Other = other(
        JSONObject().put("t", CLOSINGS)
            .putOpt("account", value.account?.let(Base64Url::encode))
            .putOpt("link", value.link?.let(Base64Url::encode))
            .put("rows", JSONArray().apply { value.rows.forEach { put(Base64Url.encode(it)) } }),
    )

    fun parseClosings(item: SyncItem.Other): DidClosings? = parse(item, CLOSINGS) { json ->
        val rows = json.optJSONArray("rows") ?: JSONArray()
        if (rows.length() > MAX_CLOSINGS) return@parse null
        DidClosings(closingOf(json.opt("account")), closingOf(json.opt("link")), (0 until rows.length()).mapNotNull { closingOf(rows.opt(it)) })
    }

    private fun closingOf(value: Any?): ByteArray? = (value as? String)?.takeIf { it.length <= MAX_CLOSING_CHARS }?.let(Base64Url::decode)

    fun lists(value: OwnLists): SyncItem.Other = other(
        JSONObject().put("t", LISTS)
            .put("lists", JSONArray().apply { value.lists.forEach { put(JSONObject().put("root", it.root).put("list", Base64Url.encode(it.blob))) } })
            .put(
                "spares",
                JSONArray().apply {
                    value.spares.forEach {
                        put(
                            JSONObject().put("root", it.root).put("peer", it.peer).put("ik", Base64Url.encode(it.ik)).put("otk", Base64Url.encode(it.otk))
                                .put("kem", Base64Url.encode(it.kem)).put("caps", it.caps),
                        )
                    }
                },
            ),
    )

    fun parseLists(item: SyncItem.Other): OwnLists? = parse(item, LISTS) { json ->
        val lists = json.optJSONArray("lists") ?: return@parse null
        val spares = json.optJSONArray("spares") ?: JSONArray()
        OwnLists(
            lists = (0 until lists.length()).map { index ->
                val entry = lists.optJSONObject(index) ?: return@parse null
                OwnList(
                    entry.optString("root").takeIf { it.startsWith("did:") } ?: return@parse null,
                    Base64Url.decode(entry.optString("list"))?.takeIf { it.size <= DeviceFrames.MAX_LIST_BYTES } ?: return@parse null,
                )
            },
            spares = (0 until spares.length()).map { index ->
                val entry = spares.optJSONObject(index) ?: return@parse null
                SpareHandOver(
                    root = entry.optString("root").takeIf { it.startsWith("did:") } ?: return@parse null,
                    peer = entry.optString("peer").takeIf { it.startsWith("did:") } ?: return@parse null,
                    ik = Base64Url.decode(entry.optString("ik"), PeerBundle.KEY_BYTES) ?: return@parse null,
                    otk = Base64Url.decode(entry.optString("otk"), PeerBundle.KEY_BYTES) ?: return@parse null,
                    kem = Base64Url.decode(entry.optString("kem"), PeerBundle.KEM_BYTES) ?: return@parse null,
                    caps = (entry.opt("caps") as? Int)?.takeIf { it in 0..PeerBundle.MAX_CAPS } ?: return@parse null,
                )
            },
        )
    }

    fun ask(value: Ask): SyncItem.Other = other(JSONObject().put("t", ASK).put("id", value.id).put("op", value.op).put("args", value.args))

    fun parseAsk(item: SyncItem.Other): Ask? = parse(item, ASK) { json ->
        val id = json.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return@parse null
        val op = json.optString("op").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return@parse null
        Ask(id, op, json.optJSONObject("args") ?: JSONObject())
    }

    fun answer(value: Answer): SyncItem.Other = other(JSONObject().put("t", ANSWER).put("id", value.id).put("ok", value.ok).put("result", value.result))

    fun parseAnswer(item: SyncItem.Other): Answer? = parse(item, ANSWER) { json ->
        val id = json.optString("id").takeIf { it.isNotBlank() && it.length <= MAX_ID } ?: return@parse null
        Answer(id, json.opt("ok") as? Boolean ?: return@parse null, json.optJSONObject("result") ?: JSONObject())
    }

    /** `ring`: the token with which our root rings [RingToken.callee], one device DID of a contact (protocol 7.7). */
    fun ring(value: RingToken): SyncItem.Other = other(JSONObject().put("t", RING).put("callee", value.callee).put("token", Base64Url.encode(value.token)))

    fun parseRing(item: SyncItem.Other): RingToken? = parse(item, RING) { json ->
        val callee = json.optString("callee").takeIf { it.startsWith("did:") && it.length <= MAX_DID } ?: return@parse null
        RingToken(callee, Base64Url.decode(json.optString("token"), RingToken.BYTES) ?: return@parse null)
    }

    fun contact(rows: List<ContactRow>): SyncItem.Other = other(
        JSONObject().put("t", CONTACT).put(
            "rows",
            JSONArray().apply {
                rows.forEach { row ->
                    put(JSONObject().put("conv", row.conv).put("kind", row.kind).put("name", row.name).put("data", JSONArray().apply { row.data.forEach { put(JSONObject(it)) } }))
                }
            },
        ),
    )

    fun parseContact(item: SyncItem.Other): List<ContactRow>? = parse(item, CONTACT) { json ->
        val array = json.optJSONArray("rows")?.takeIf { it.length() in 1..MAX_CONTACT_ROWS } ?: return@parse null
        (0 until array.length()).map { index ->
            val entry = array.optJSONObject(index) ?: return@parse null
            val data = entry.optJSONArray("data") ?: JSONArray()
            if (data.length() > MAX_CONTACT_RECORDS) return@parse null
            ContactRow(
                conv = entry.optString("conv").takeIf { it.isNotBlank() } ?: return@parse null,
                kind = entry.optString("kind").takeIf { it == KIND_DIRECT || it == KIND_GROUP } ?: return@parse null,
                name = entry.optString("name"),
                data = (0 until data.length()).map { (data.optJSONObject(it) ?: return@parse null).toString() },
            )
        }
    }

    /** The body of a `sync` frame that tells a device to leave the account. */
    fun unlinkBody(): JSONObject = bodyOf(UNLINK)

    /** The body of a `sync` frame that tells the main device that this device left. */
    fun leftBody(): JSONObject = bodyOf(LEFT)

    private fun bodyOf(t: String): JSONObject = JSONObject().put("items", JSONArray().put(SyncWire.encode(bare(t))))

    fun bare(t: String): SyncItem.Other = other(JSONObject().put("t", t))

    private fun other(json: JSONObject) = SyncItem.Other(json.getString("t"), json.toString())

    private inline fun <T> parse(item: SyncItem.Other, t: String, read: (JSONObject) -> T?): T? {
        if (item.t != t) return null
        return try {
            read(JSONObject(item.json))
        } catch (e: JSONException) {
            null
        }
    }
}
