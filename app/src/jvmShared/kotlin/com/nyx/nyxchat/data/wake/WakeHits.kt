package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.notification.WakeNotifier
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import com.nyx.nyxchat.utils.logging.Logger
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the app does with a piece of the wake log, the same for the closed-app job, the foreground
 * service and the open app: match the entries against the tags of every wake key, post the
 * notification of a hit unless its slot is muted, remember which slots hit, and move the cursor past
 * what was read and the stored days with it. It reads and writes the [WakeTagStore] and posts through the
 * [WakeNotifier] of the push path, so a notification here is the one a push wake posts. A tag, a key
 * and a count never reach a log line.
 */
@Singleton
class WakeHits internal constructor(
    private val store: WakeTagStore,
    private val notifier: WakeNotifier,
    private val clock: () -> Long,
) {
    @Inject
    constructor(store: WakeTagStore, notifier: WakeNotifier) : this(store, notifier, System::currentTimeMillis)

    /** The ids of the slots [page] hit, each once; entries before the cursor hit nothing, nor do those of a day the store holds no tags for. */
    fun apply(page: WakeLogPage): Set<String> {
        val state = store.read()
        val now = clock()
        // A day that has not begun, in a page or in the stored cursor, would silence every later page. The server's day may be
        // one ahead of a clock that runs behind: its first pages are taken, or a hit is lost until the device's midnight.
        val latestDay = now / DAY_MS + 1
        if (page.day > latestDay) return emptySet()
        val cursor = state.cursor?.takeIf { it.day <= latestDay }
        if (cursor != null && (page.day < cursor.day || (page.day == cursor.day && page.endIndex <= cursor.index))) return emptySet()
        val skip = if (cursor != null && page.day == cursor.day) (cursor.index - page.firstIndex).coerceIn(0, page.entries.size.toLong()).toInt() else 0

        val owners = HashMap<Long, WakeSlot>()
        state.days[page.day]?.let { day ->
            val tags = ByteBuffer.wrap(day.bytes)
            state.slots.forEachIndexed { i, slot ->
                for (n in 0 until AppConstants.Mailbox.TAGS_PER_DAY) owners[tags.getLong((i * AppConstants.Mailbox.TAGS_PER_DAY + n) * AppConstants.Mailbox.TAG_BYTES)] = slot
            }
        }
        val hit = LinkedHashMap<String, WakeSlot>()
        for (i in skip until page.entries.size) owners[page.entries[i]]?.let { hit[it.id] = it }

        val notify = hit.values.any { it.muteUntilMs <= now }
        try {
            store.update {
                it.copy(
                    cursor = WakeCursor(page.day, page.endIndex),
                    days = it.days.filterKeys { day -> day >= page.day }.let { kept -> if (kept.size == it.days.size) it.days else kept },
                    pending = it.pending + hit.keys,
                )
            }
        } catch (e: java.io.IOException) {
            Logger.w(TAG, "Wake cursor not written")
        }
        if (notify) notifier.notifyWake(setOf(NotificationKind.MESSAGE))
        return hit.keys.toSet()
    }

    private companion object {
        const val TAG = "WakeHits"
        const val DAY_MS = 86_400_000L
    }
}
