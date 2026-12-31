package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.storage.FolderAppDirs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WakeTagStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val keystore = JcaPushKeystore()
    private val day = 20_000L
    private var now = day * DAY_MS + 5_000L

    private fun key(seed: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + seed).toByte() })

    private fun store() = WakeTagStore(keystore, { now }, FolderAppDirs { folder.root }, ::AndroidAtomicBytes)

    private fun opened(): String = String(keystore.openState(File(folder.root, "wake/state").readBytes(), WakeTagStore.STATE_AAD), Charsets.UTF_8)

    @Test
    fun `a fresh store is empty, and building it writes nothing`() {
        val store = store()

        assertEquals(WakeState(), store.read())
        assertFalse(File(folder.root, "wake").exists())
    }

    @Test
    fun `slots, mutes, cursor and pending hits survive a new store over the same file`() {
        store().apply {
            sync(listOf(WakeKey(key(1), 1_000L), WakeKey(key(2))))
            update { it.copy(cursor = WakeCursor(day, 3), pending = setOf(WakeSlot.id(key(2)))) }
        }

        val state = store().read()

        assertEquals(1_000L, state.slots.single { it.id == WakeSlot.id(key(1)) }.muteUntilMs)
        assertEquals(WakeCursor(day, 3), state.cursor)
        assertEquals(setOf(WakeSlot.id(key(2))), state.pending)
    }

    @Test
    fun `after sync the file holds no key bytes and no kind, and exactly the window's days`() {
        val keys = listOf(key(1), key(2))
        store().sync(keys.map { WakeKey(it) })

        val text = opened()
        val bytes = File(folder.root, "wake/state").readBytes()

        keys.forEach { key ->
            assertFalse(key in text)
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains(key))
        }
        assertFalse("kind" in text.lowercase() || "CHAT" in text || "CONNECTION" in text)
        assertEquals(((day - 6)..(day + 8)).toSet(), store().read().days.keys)
    }

    @Test
    fun `the days hold each slot's tags in slot order`() {
        val state = store().apply { sync(listOf(WakeKey(key(1)))) }.read()

        val index = state.slots.indexOfFirst { it.id == WakeSlot.id(key(1)) }
        val bytes = state.days.getValue(day + 3).bytes
        val own = WakeTags.dayBytes(Base64.getUrlDecoder().decode(key(1)), day + 3)

        assertEquals(state.slots.size * 48 * 8, bytes.size)
        assertTrue(own.contentEquals(bytes.copyOfRange(index * 48 * 8, (index + 1) * 48 * 8)))
    }

    @Test
    fun `the padding is the same at every rebuild, and only a new seed changes it`() {
        fun padIds(store: WakeTagStore) = store.read().slots.map { it.id }.toSet() - setOf(WakeSlot.id(key(1)), WakeSlot.id(key(2)))

        val first = store().apply { sync(listOf(WakeKey(key(1)), WakeKey(key(2)))) }
        val ids = padIds(first)
        // An unlock builds a new store over the same file and syncs the same keys again
        val again = store().apply { sync(listOf(WakeKey(key(1)), WakeKey(key(2)))) }
        again.register(key(3))
        again.unregister(key(3))

        assertEquals(14, ids.size)
        assertEquals(ids, padIds(again))
        assertEquals(first.read().days.getValue(day).tagSet(), again.read().days.getValue(day).tagSet())
        assertNotEquals(ids, padIds(store().apply { sync(listOf(WakeKey(key(1)), WakeKey(key(2))), ByteArray(32) { 9 }) }))
    }

    private fun DayTags.tagSet(): Set<List<Byte>> = bytes.toList().chunked(8).toSet()

    @Test
    fun `the slot count is a multiple of 16, and there is none without a mailbox`() {
        val store = store()

        store.sync(List(17) { WakeKey(key(it)) })
        assertEquals(32, store.read().slots.size)

        store.sync(List(16) { WakeKey(key(it)) })
        assertEquals(16, store.read().slots.size)

        store.sync(emptyList())
        assertEquals(WakeState(), store.read())
    }

    @Test
    fun `a wake key resolves to its slot id, and a pending slot is dropped with its mailbox`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1)), WakeKey(key(2))))
        store.update { it.copy(pending = setOf(WakeSlot.id(key(1)), WakeSlot.id(key(2)))) }

        store.sync(listOf(WakeKey(key(1))))

        assertEquals(setOf(WakeSlot.id(key(1))), store.read().pending)
        store.settle(WakeSlot.id(key(1)))
        assertEquals(emptySet<String>(), store.read().pending)
    }

    @Test
    fun `register, mute and unregister change the slots after a sync, and do nothing before one`() {
        val store = store()
        store.register(key(1))
        assertEquals(WakeState(), store.read())

        store.sync(listOf(WakeKey(key(1))))
        store.register(key(2))
        store.mute(key(2), 77L)
        assertEquals(77L, store.read().slots.single { it.id == WakeSlot.id(key(2)) }.muteUntilMs)

        store.unregister(key(2))
        assertEquals(null, store.read().slots.firstOrNull { it.id == WakeSlot.id(key(2)) })
    }

    @Test
    fun `a sync after the cursor moved keeps only the days from the cursor on`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1))))
        store.update { it.copy(cursor = WakeCursor(day + 1, 0)) }

        store.sync(listOf(WakeKey(key(1))))

        assertEquals(((day + 1)..(day + 8)).toSet(), store.read().days.keys)
    }

    @Test
    fun `the window rolls forward with the clock`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1))))

        now += 3 * DAY_MS
        store.sync(listOf(WakeKey(key(1))))

        assertEquals(((day - 3)..(day + 11)).toSet(), store.read().days.keys)
    }

    @Test
    fun `clear deletes the file and the next store starts empty`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1))))

        store.clear()

        assertFalse(File(folder.root, "wake/state").exists())
        assertEquals(WakeState(), store.read())
        assertEquals(WakeState(), store().read())
    }

    @Test
    fun `a page that moves the cursor rewrites the state file and leaves the days file alone`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1))))
        val daysFile = File(folder.root, "wake/days")
        val before = daysFile.readBytes()
        daysFile.setLastModified(1_000L)

        store.update { it.copy(cursor = WakeCursor(day, 9), pending = setOf("x")) }

        assertEquals(1_000L, daysFile.lastModified())
        assertTrue(before.contentEquals(daysFile.readBytes()))
        assertEquals(WakeCursor(day, 9), store().read().cursor)
        assertEquals(((day - 6)..(day + 8)).toSet(), store().read().days.keys)
    }

    @Test
    fun `days laid out for another slot list read as empty`() {
        val store = store()
        store.sync(listOf(WakeKey(key(1))))
        val other = File(folder.root, "wake/days").readBytes()
        store.sync(listOf(WakeKey(key(1)), WakeKey(key(2))))
        File(folder.root, "wake/days").writeBytes(other)

        assertEquals(emptySet<Long>(), store().read().days.keys)
    }

    @Test
    fun `a state the key no longer opens reads as empty until the next write`() {
        store().sync(listOf(WakeKey(key(1))))
        keystore.stateKeyLost = true

        assertEquals(WakeState(), store().read())
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
