package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.data.push.JcaPushKeystore
import com.nyx.nyxchat.data.storage.AndroidAtomicBytes
import com.nyx.nyxchat.data.storage.FolderAppDirs
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WakeHitsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val day = 20_000L
    private val keyBytes = ByteArray(32) { it.toByte() }
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes)
    private val slot = WakeSlot.id(key)
    private val otherKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private var now = day * 86_400_000L + 1_000L
    private val notified = mutableListOf<Set<NotificationKind>>()
    private val store = WakeTagStore(JcaPushKeystore(), { now }, FolderAppDirs { folder.root }, ::AndroidAtomicBytes)
    private val hits = WakeHits(
        store,
        object : WakeNotifier {
            override fun notifyWake(kinds: Set<NotificationKind>) {
                notified += kinds
            }

            override fun canShowMessageWakes() = true

            override fun canShowRing() = true
        },
    ) { now }

    private fun own(n: Int) = WakeTags.tag(keyBytes, day, n)

    @Test
    fun `a log with one own tag gives one notification and a pending hit`() {
        store.sync(listOf(WakeKey(key)))

        val hit = hits.apply(WakeLogPage(day, 0, longArrayOf(11L, own(3), 12L)))

        assertEquals(setOf(slot), hit)
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notified)
        assertEquals(setOf(slot), store.read().pending)
        assertEquals(WakeCursor(day, 3), store.read().cursor)
    }

    @Test
    fun `a page of a day that has not begun moves nothing`() {
        store.sync(listOf(WakeKey(key)))

        val hit = hits.apply(WakeLogPage(day + 2, 0, longArrayOf(WakeTags.tag(keyBytes, day + 2, 0))))

        assertEquals(emptySet<String>(), hit)
        assertEquals(null, store.read().cursor)
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
    }

    @Test
    fun `a device clock behind the server's midnight still takes the first page of the next day`() {
        store.sync(listOf(WakeKey(key)))

        val hit = hits.apply(WakeLogPage(day + 1, 0, longArrayOf(WakeTags.tag(keyBytes, day + 1, 0))))

        assertEquals(setOf(slot), hit)
        assertEquals(WakeCursor(day + 1, 1), store.read().cursor)
    }

    @Test
    fun `a stored cursor ahead of today is clamped, so today's entries still hit`() {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day + 40, 0)) }

        val hit = hits.apply(WakeLogPage(day, 0, longArrayOf(own(0))))

        assertEquals(setOf(slot), hit)
        assertEquals(WakeCursor(day, 1), store.read().cursor)
    }

    @Test
    fun `two own tags of one key still give one notification of its kind`() {
        store.sync(listOf(WakeKey(key)))

        hits.apply(WakeLogPage(day, 0, longArrayOf(own(0), own(1))))

        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notified)
    }

    @Test
    fun `a muted key gives no notification but is still pending`() {
        store.sync(listOf(WakeKey(key)))
        store.mute(key, now + 1)

        hits.apply(WakeLogPage(day, 0, longArrayOf(own(0))))

        assertEquals(emptyList<Set<NotificationKind>>(), notified)
        assertEquals(setOf(slot), store.read().pending)
    }

    @Test
    fun `a mute that has ended gives the notification again`() {
        store.sync(listOf(WakeKey(key)))
        store.mute(key, now)

        hits.apply(WakeLogPage(day, 0, longArrayOf(own(0))))

        assertEquals(1, notified.size)
    }

    @Test
    fun `an entry before the cursor gives nothing`() {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day, 2)) }

        val hit = hits.apply(WakeLogPage(day, 0, longArrayOf(own(0), 5L)))

        assertEquals(emptySet<String>(), hit)
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
        assertEquals(WakeCursor(day, 2), store.read().cursor)
    }

    @Test
    fun `an entry at or after the cursor of a page that straddles it counts`() {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day, 1)) }

        val hit = hits.apply(WakeLogPage(day, 0, longArrayOf(own(0), own(1))))

        assertEquals(setOf(slot), hit)
        assertEquals(WakeCursor(day, 2), store.read().cursor)
    }

    @Test
    fun `a page of an earlier day than the cursor is ignored`() {
        store.sync(listOf(WakeKey(key)))
        store.update { it.copy(cursor = WakeCursor(day + 1, 0)) }
        now = (day + 1) * 86_400_000L + 1_000L

        assertEquals(emptySet<String>(), hits.apply(WakeLogPage(day, 0, longArrayOf(own(0)))))
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
    }

    @Test
    fun `a tag of another day does not match`() {
        store.sync(listOf(WakeKey(key)))

        val hit = hits.apply(WakeLogPage(day + 1, 0, longArrayOf(own(0))))

        assertEquals(emptySet<String>(), hit)
    }

    @Test
    fun `hits of two slots notify once and mark both pending`() {
        store.sync(listOf(WakeKey(key), WakeKey(otherKey)))
        val other = WakeTags.tag(Base64.getUrlDecoder().decode(otherKey), day, 0)

        val hit = hits.apply(WakeLogPage(day, 0, longArrayOf(own(0), other)))

        assertEquals(setOf(slot, WakeSlot.id(otherKey)), hit)
        assertEquals(listOf(setOf(NotificationKind.MESSAGE)), notified)
    }

    @Test
    fun `a day outside the stored window hits nothing`() {
        store.sync(listOf(WakeKey(key)))
        now = (day + 20) * 86_400_000L
        val far = day + 9

        val hit = hits.apply(WakeLogPage(far, 0, longArrayOf(WakeTags.tag(keyBytes, far, 0))))

        assertEquals(emptySet<String>(), hit)
        assertEquals(emptyList<Set<NotificationKind>>(), notified)
    }

    @Test
    fun `moving the cursor to a day drops the earlier days`() {
        store.sync(listOf(WakeKey(key)))
        val before = store.read().days.keys

        hits.apply(WakeLogPage(day, 0, longArrayOf(own(0))))

        assertEquals(before.filter { it >= day }.toSet(), store.read().days.keys)
    }

    @Test
    fun `only a muted slot hitting notifies nobody, another unmuted one still does`() {
        store.sync(listOf(WakeKey(key, now + 1), WakeKey(otherKey)))
        val other = WakeTags.tag(Base64.getUrlDecoder().decode(otherKey), day, 0)

        hits.apply(WakeLogPage(day, 0, longArrayOf(own(0), other)))

        assertEquals(1, notified.size)
    }
}
