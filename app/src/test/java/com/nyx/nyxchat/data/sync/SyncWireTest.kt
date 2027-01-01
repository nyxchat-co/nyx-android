package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.sync.SyncRules
import com.nyx.nyxchat.domain.sync.SyncWire
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class SyncWireTest {

    private val fixture = JSONObject(checkNotNull(javaClass.getResourceAsStream("/sync_v1.json")).use { String(it.readBytes(), Charsets.UTF_8) })
    private val body = fixture.getJSONObject("sync").getJSONObject("body")

    /** What 1.0.3 added, in a file of its own. */
    private val state = JSONObject(checkNotNull(javaClass.getResourceAsStream("/sync_state_v1.json")).use { String(it.readBytes(), Charsets.UTF_8) }).getJSONObject("sync").getJSONObject("body")

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        is Number -> value.toLong()
        else -> value
    }

    private fun conv() = body.getJSONArray("items").getJSONObject(3)

    @Test
    fun `the type is the one the fixture names`() {
        assertTrue(SyncWire.TYPE.endsWith("/" + fixture.getJSONObject("sync").getString("type")))
    }

    @Test
    fun `every item of the fixture is read, with its kind`() {
        val kinds = (0 until body.getJSONArray("items").length()).map { body.getJSONArray("items").getJSONObject(it).getString("t") }

        assertEquals(kinds, SyncWire.parse(body).map { it.t })
        val added = SyncWire.parse(state).map { it.t }
        assertTrue((kinds + added).toSet().containsAll(SyncRules.KINDS))
    }

    @Test
    fun `a report of a mailbox says so, and one without the member is of none`() {
        val marked = fixture.getJSONObject("device_keys_mailbox")
        val keys = LinkItems.parseDeviceKeys(SyncWire.parseItem(marked.toString()) as SyncItem.Other)!!
        assertTrue(keys.mailbox)
        assertEquals(plain(marked), plain(JSONObject(LinkItems.deviceKeys(keys).json)))

        val without = JSONObject(marked.toString()).apply { remove("mailbox") }
        val unmarked = LinkItems.parseDeviceKeys(SyncWire.parseItem(without.toString()) as SyncItem.Other)!!
        assertFalse(unmarked.mailbox)
        assertFalse("mailbox" in LinkItems.deviceKeys(unmarked).json)
    }

    @Test
    fun `each item of the state fixture is written back as it was read`() {
        val originals = state.getJSONArray("items").let { items -> (0 until items.length()).map { items.getJSONObject(it) } }

        val typed = SyncWire.parse(state)

        assertEquals(originals.map(::plain), typed.map { plain(SyncWire.encode(it)) })
        val conv = typed.filterIsInstance<SyncItem.Conv>().single()
        assertEquals(false to true, conv.shareAvatar to conv.unread)
        val settings = typed.filterIsInstance<SyncItem.Settings>().single()
        assertEquals(1799999999000L to true, settings.nameRev to settings.holdsUnmoved)
        // Only `true` says it: an item without the member, or with anything else in it, says nothing
        assertFalse(SyncWire.parse(body).filterIsInstance<SyncItem.Settings>().single().holdsUnmoved)
        for (value in listOf<Any>(false, "true", 1, JSONObject.NULL)) {
            assertFalse("$value", (SyncWire.parseItem(JSONObject().put("t", "settings").put("rev", 1).put("holds_unmoved", value).toString()) as SyncItem.Settings).holdsUnmoved)
        }
        // Absent from an app that does not send them, which is no change
        assertEquals(null to null, SyncWire.parse(body).filterIsInstance<SyncItem.Conv>().single().let { it.shareAvatar to it.unread })
        assertEquals(listOf(null, "6f1c2a34-9b1e-4c6f-8a52-0d3b7e5a1f20"), typed.filterIsInstance<SyncItem.Picture>().take(2).map { it.conv })
        assertEquals(listOf(true, true, false), typed.filterIsInstance<SyncItem.Picture>().map { it.jpeg != null })
        assertEquals(1800007200000L, typed.filterIsInstance<SyncItem.Sent>().single().sentAt)
        assertEquals(null, SyncWire.parse(body).filterIsInstance<SyncItem.Sent>().first().sentAt)
    }

    @Test
    fun `a sent_at that is no positive number counts as absent`() {
        for (value in listOf<Any>(0, -1, 0.5, "1800007200000", true, JSONObject.NULL)) {
            val item = JSONObject().put("t", "sent").put("conv", "c1").put("inner", JSONObject()).put("sent_at", value)

            assertEquals("$value", null, (SyncWire.parseItem(item.toString()) as SyncItem.Sent).sentAt)
        }
    }

    @Test
    fun `a picture that is too large or no JPEG, or names no chat, is left out`() {
        fun picture() = JSONObject().put("t", "picture").put("rev", 1)
        fun encoded(size: Int, first: Int = 0xFF) = Base64.getEncoder().encodeToString(ByteArray(size).also { bytes -> listOf(first, 0xD8, 0xFF).forEachIndexed { i, byte -> bytes[i] = byte.toByte() } })
        val broken = mapOf(
            "over 32768 bytes" to picture().put("jpeg", encoded(32_769)),
            "no JPEG" to picture().put("jpeg", encoded(100, first = 0)),
            "not base64" to picture().put("jpeg", "!!!!"),
            "not a text" to picture().put("jpeg", 5),
            "a conv that names nothing" to picture().put("conv", ""),
            "no rev" to JSONObject().put("t", "picture"),
        )

        for ((why, item) in broken) {
            assertEquals(why, emptyList<String>(), SyncWire.parse(JSONObject().put("items", JSONArray().put(item))).map { it.t })
        }
        assertEquals(listOf("picture"), SyncWire.parse(JSONObject().put("items", JSONArray().put(picture().put("jpeg", encoded(32_768))))).map { it.t })
    }

    @Test
    fun `each typed item of the fixture is written back as it was read`() {
        val typed = SyncWire.parse(body).filter { it !is SyncItem.Other }
        val originals = body.getJSONArray("items").let { items -> (0 until items.length()).map { items.getJSONObject(it) } }.filter { it.getString("t") in typed.map { item -> item.t } }

        assertEquals(6, typed.size)
        assertEquals(originals.map(::plain), typed.map { plain(SyncWire.encode(it)) })
    }

    @Test
    fun `the conv item of the fixture carries its state`() {
        val item = SyncWire.parse(body).filterIsInstance<SyncItem.Conv>().single()

        assertEquals(3L, item.rev)
        assertEquals(0L, item.muteUntil)
        assertTrue(item.pinned)
        assertEquals("Ana", item.nickname)
    }

    @Test
    fun `the contact item of the fixture reads as a chat with its rows record, and writes back`() {
        val item = SyncWire.parse(body).single { it.t == LinkItems.CONTACT } as SyncItem.Other
        val original = JSONObject(item.json)

        val rows = checkNotNull(LinkItems.parseContact(item))

        assertEquals(1, rows.size)
        assertEquals(LinkItems.KIND_DIRECT, rows[0].kind)
        assertEquals("Ana", rows[0].name)
        assertEquals(original.getJSONArray("rows").getJSONObject(0).getString("conv"), rows[0].conv)
        assertEquals("conversations", JSONObject(rows[0].data.single()).getString("t"))
        assertEquals(plain(original), plain(JSONObject(LinkItems.contact(rows).json)))
    }

    @Test
    fun `an item that is unreadable or of an unknown kind is left out and the others stay`() {
        val good = JSONObject().put("t", "read").put("conv", "c").put("until", 5)
        val broken = mapOf(
            "no conv" to JSONObject().put("t", "read").put("until", 5),
            "negative until" to JSONObject().put("t", "read").put("conv", "c").put("until", -1),
            "pinned not a boolean" to conv().let { JSONObject(it.toString()).put("pinned", "yes") },
            "inner not an object" to JSONObject().put("t", "sent").put("conv", "c").put("inner", "text"),
            "ids not a list" to JSONObject().put("t", "local-delete").put("conv", "c").put("ids", "w1"),
            "unknown kind" to JSONObject().put("t", "teleport"),
            "no kind" to JSONObject().put("conv", "c"),
        )

        for ((why, item) in broken) {
            val items = SyncWire.parse(JSONObject().put("items", JSONArray().put(item).put(good)))

            assertEquals(why, listOf("read"), items.map { it.t })
        }
    }

    @Test
    fun `a read whose ids are missing, no list or too many stands with no message named`() {
        val read = JSONObject().put("t", "read").put("conv", "c").put("until", 5)
        val full = (1..SyncWire.MAX_IDS).map { "w$it" }
        val table = listOf<Triple<String, Any?, List<String>?>>(
            Triple("missing", null, null),
            Triple("no list", "w1", null),
            Triple("none", JSONArray(), emptyList()),
            Triple("500", JSONArray(full), full),
            Triple("501", JSONArray(full + "w501"), null),
            Triple("too long", JSONArray((1..400).map { "$it".padEnd(64, 'w') }), null),
        )

        for ((why, ids, named) in table) {
            val item = SyncWire.parseItem(JSONObject(read.toString()).putOpt("ids", ids).toString()) as SyncItem.Read
            assertEquals(why, Triple("c", 5L, named), Triple(item.conv, item.until, item.ids))
        }
    }

    @Test
    fun `a local-delete holds at most 500 ids, the rest is cut and what is no id is left out`() {
        val ids = JSONArray((0..SyncWire.MAX_IDS + 20).map { "id$it" }).put(7).put("")
        val item = JSONObject().put("t", "local-delete").put("conv", "c").put("ids", ids)

        val parsed = SyncWire.parse(JSONObject().put("items", JSONArray().put(item))).single() as SyncItem.LocalDelete

        assertEquals((0 until SyncWire.MAX_IDS).map { "id$it" }, parsed.ids)
    }

    @Test
    fun `a name and a nickname are cut at 256 characters and an empty one reads as none`() {
        val long = "n".repeat(300)
        val items = SyncWire.parse(
            JSONObject().put(
                "items",
                JSONArray()
                    .put(JSONObject().put("t", "settings").put("rev", 1).put("name", long).put("level", ""))
                    .put(conv().put("nickname", "")),
            ),
        )

        assertEquals("n".repeat(256), (items[0] as SyncItem.Settings).name)
        assertEquals(null, (items[0] as SyncItem.Settings).level)
        assertEquals(null, (items[1] as SyncItem.Conv).nickname)
    }

    @Test
    fun `a body that is not an item list reads as no items, and a frame holds at most 256`() {
        assertEquals(emptyList<SyncItem>(), SyncWire.parse("text"))
        assertEquals(emptyList<SyncItem>(), SyncWire.parse(JSONObject().put("items", "x")))

        val many = JSONArray((0 until SyncWire.MAX_ITEMS + 10).map { JSONObject().put("t", "unlink") })

        assertEquals(SyncWire.MAX_ITEMS, SyncWire.parse(JSONObject().put("items", many)).size)
    }
}
