package com.nyx.nyxchat.data.wake

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.data.storage.AppDirs
import com.nyx.nyxchat.data.storage.AtomicBytes
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.memberNames
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import kotlin.random.asKotlinRandom

/**
 * Keeps the [WakeState] in `noBackupFilesDir/wake/state`, sealed under the Keystore key the push
 * state uses ([PushKeystore]: no user authentication), so the closed app can read it before any PIN
 * and with no Navia or SQLCipher key. No backup carries that directory; the device wipe empties it
 * and erases the key.
 *
 * The file holds slot ids and precomputed tags, never a wake key and never a mailbox kind. The
 * open app hands the keys in ([sync], [register], [mute], [unregister]); the store derives the
 * slots and the tags for the days from the cursor to [AppConstants.Mailbox.WAKE_AHEAD_DAYS] past
 * today and forgets the keys, except in memory for the next call of the same process. The slot list
 * is padded with ids and tags that look like a mailbox's, to a multiple of [AppConstants.Mailbox.WAKE_SLOT_PAD],
 * and empty when there is no mailbox. The padding is derived from a seed that the open app keeps
 * behind the PIN ([WakeTags.padKey]), so it is the same at every rebuild: two images of the file
 * taken across an unlock do not tell the real slots from the padding.
 *
 * Read once and kept in memory; every write goes to the file first. A state that cannot be read
 * stands for an empty one and is replaced by the next write. Every call blocks on the file and the
 * Keystore, so callers make them off the main thread. Constructing this class touches nothing.
 */
class WakeTagStore(
    private val keystore: PushKeystore,
    private val clock: () -> Long,
    private val dirs: AppDirs,
    private val atomicBytes: (File) -> AtomicBytes,
) {
    private val directory: File get() = File(dirs.noBackupFiles, DIRECTORY)

    private val file: AtomicBytes by lazy { atomicBytes(File(directory, STATE_FILE)) }

    /** The tags of the days, apart from [file] so that a page of the log, which moves the cursor, does not seal them again. */
    private val daysFile: AtomicBytes by lazy { atomicBytes(File(directory, DAYS_FILE)) }

    /** The days as last read or written, to tell whether a write changes them. */
    private var savedDays: Map<Long, DayTags>? = null
    private val lock = Any()
    private val random = SecureRandom()
    private var cached: WakeState? = null

    /** The keys the last [sync] of this process left, with their mutes; null until there was one. */
    private var known: LinkedHashMap<String, Long>? = null

    /** The seed of the padding, handed in with the keys and kept as long as they are. */
    private var padSeed: ByteArray? = null

    fun read(): WakeState = synchronized(lock) { load() }

    /**
     * Writes what [transform] makes of the state, when it changes it, and returns the result.
     *
     * @throws IOException when the state could not be written; it stays as it was
     */
    fun update(transform: (WakeState) -> WakeState): WakeState = synchronized(lock) {
        val current = load()
        val next = transform(current)
        if (next != current) save(next)
        next
    }

    /**
     * Makes the slots exactly those of [keys], and their tags the window's. The cursor stays, and a
     * pending hit of a slot that is gone does not. [padSeed] (32 bytes) fixes the padding slots.
     *
     * @throws IOException when the state could not be written
     */
    fun sync(keys: List<WakeKey>, padSeed: ByteArray) {
        synchronized(lock) {
            this.padSeed?.fill(0)
            this.padSeed = padSeed.copyOf()
            known = LinkedHashMap<String, Long>().apply { keys.forEach { put(it.key, it.muteUntilMs) } }
            rebuild()
        }
    }

    /** Adds [key], keeping a mute it already has. Nothing until the first [sync] of the process, which has every mailbox. */
    fun register(key: String) {
        synchronized(lock) {
            val keys = known ?: return
            if (key in keys) return
            keys[key] = 0L
            rebuild()
        }
    }

    fun unregister(key: String) {
        synchronized(lock) {
            val keys = known ?: return
            if (keys.remove(key) == null) return
            rebuild()
        }
    }

    /** Mutes [key] until [untilMs], epoch milliseconds; 0 lifts it. */
    fun mute(key: String, untilMs: Long) {
        synchronized(lock) {
            val keys = known ?: return
            if (keys[key] == null || keys[key] == untilMs) return
            keys[key] = untilMs
            rebuild()
        }
    }

    /** The ids of the slots that hit since the last call, which then forgets them. */
    fun takePending(): Set<String> = synchronized(lock) {
        val pending = load().pending
        if (pending.isNotEmpty()) update { it.copy(pending = emptySet()) }
        pending
    }

    /** Forgets the keys the last [sync] left in memory, when the session that held them ends. */
    fun forgetKeys() {
        synchronized(lock) {
            known = null
            padSeed?.fill(0)
            padSeed = null
        }
    }

    /** Deletes the state: duress and reset. */
    fun clear() {
        synchronized(lock) {
            file.delete()
            daysFile.delete()
            savedDays = null
            cached = WakeState()
            known = null
            padSeed?.fill(0)
            padSeed = null
        }
    }

    private fun load(): WakeState {
        cached?.let { return it }
        val state = if (file.exists()) decode() else WakeState()
        savedDays = state.days
        cached = state
        return state
    }

    private fun rebuild() {
        val keys = known ?: return
        val seed = padSeed ?: return
        val today = clock() / DAY_MS
        val state = load()
        val first = maxOf(state.cursor?.day ?: Long.MIN_VALUE, today - (AppConstants.Mailbox.WAKE_RETENTION_DAYS - 1))
        val last = today + AppConstants.Mailbox.WAKE_AHEAD_DAYS + 1
        val real = keys.map { (key, mute) -> Triple(Base64.getUrlDecoder().decode(key), WakeSlot.id(key), mute) }
        val padding = if (real.isEmpty()) 0 else (AppConstants.Mailbox.WAKE_SLOT_PAD - real.size % AppConstants.Mailbox.WAKE_SLOT_PAD) % AppConstants.Mailbox.WAKE_SLOT_PAD
        // Indices below real.size are the mailboxes, the ones from there on the padding slots
        val padKeys = List(padding) { WakeTags.padKey(seed, it) }
        val order: List<Int> = (0 until real.size + padding).shuffled(random.asKotlinRandom())
        val slots = order.map { i -> if (i < real.size) WakeSlot(real[i].second, real[i].third) else WakeSlot(WakeTags.slotId(padKeys[i - real.size])) }
        val days = if (real.isEmpty()) {
            emptyMap()
        } else {
            (first..last).associateWith { day ->
                val out = ByteBuffer.allocate(slots.size * DAY_BYTES)
                order.forEach { i -> out.put(WakeTags.dayBytes(if (i < real.size) real[i].first else padKeys[i - real.size], day)) }
                DayTags(out.array())
            }
        }
        val ids = slots.map { it.id }.toSet()
        update { it.copy(slots = slots, days = days, pending = it.pending.filter { id -> id in ids }.toSet()) }
    }

    private fun decode(): WakeState = try {
        val json = JSONObject(String(keystore.openState(file.read(), STATE_AAD), Charsets.UTF_8))
        val slots = json.getJSONArray(FIELD_SLOTS)
        val pending = json.getJSONArray(FIELD_PENDING)
        val slotList = (0 until slots.length()).map { i ->
            val row = slots.getJSONObject(i)
            WakeSlot(row.getString(FIELD_ID), row.getLong(FIELD_MUTE))
        }
        WakeState(
            slots = slotList,
            days = readDays(slotList),
            cursor = json.optJSONObject(FIELD_CURSOR)?.let { WakeCursor(it.getLong(FIELD_DAY), it.getLong(FIELD_INDEX)) },
            pending = (0 until pending.length()).map(pending::getString).toSet(),
            mainDialAt = json.optLong(FIELD_MAIN_DIAL),
        )
    } catch (e: Exception) {
        Logger.w(TAG, "Wake state unreadable (${e.javaClass.simpleName}); it reads as empty until the next write")
        WakeState()
    }

    /**
     * The days file holds the digest of the slot list its tags are laid out for. A crash between the
     * two writes, or a file of another list, reads as no days until the next [sync] rebuilds them.
     */
    private fun readDays(slots: List<WakeSlot>): Map<Long, DayTags> = try {
        if (!daysFile.exists()) {
            emptyMap()
        } else {
            val json = JSONObject(String(keystore.openState(daysFile.read(), DAYS_AAD), Charsets.UTF_8))
            val days = json.getJSONObject(FIELD_DAYS)
            if (json.getString(FIELD_LAYOUT) != layoutOf(slots)) {
                emptyMap()
            } else {
                days.memberNames().asSequence().associate { day -> day.toLong() to DayTags(Base64.getDecoder().decode(days.getString(day))) }
            }
        }
    } catch (e: Exception) {
        Logger.w(TAG, "Wake days unreadable (${e.javaClass.simpleName}); they read as empty until the next sync")
        emptyMap()
    }

    private fun layoutOf(slots: List<WakeSlot>): String = Base64.getEncoder().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(slots.joinToString(",") { it.id }.toByteArray(Charsets.US_ASCII)),
    )

    private fun save(state: WakeState) {
        // The days go first: a crash between the two files leaves a layout the state does not match
        if (savedDays !== state.days && savedDays != state.days) {
            val days = JSONObject()
                .put(FIELD_LAYOUT, layoutOf(state.slots))
                .put(FIELD_DAYS, JSONObject().apply { state.days.forEach { (day, tags) -> put(day.toString(), Base64.getEncoder().encodeToString(tags.bytes)) } })
            seal(daysFile, days, DAYS_AAD)
            savedDays = state.days
        }
        val json = JSONObject()
            .put(FIELD_SLOTS, JSONArray(state.slots.map { JSONObject().put(FIELD_ID, it.id).put(FIELD_MUTE, it.muteUntilMs) }))
            .put(FIELD_PENDING, JSONArray(state.pending.toList()))
            .put(FIELD_MAIN_DIAL, state.mainDialAt)
        state.cursor?.let { json.put(FIELD_CURSOR, JSONObject().put(FIELD_DAY, it.day).put(FIELD_INDEX, it.index)) }
        seal(file, json, STATE_AAD)
        cached = state
    }

    private fun seal(target: AtomicBytes, json: JSONObject, aad: ByteArray) {
        directory.mkdirs()
        try {
            target.write(keystore.sealState(json.toString().toByteArray(Charsets.UTF_8), aad))
        } catch (e: Exception) {
            throw if (e is IOException) e else IOException("The wake state was not written", e)
        }
    }

    internal companion object {
        private const val TAG = "WakeTagStore"
        private const val DIRECTORY = "wake"
        private const val STATE_FILE = "state"
        private const val DAYS_FILE = "days"
        internal val STATE_AAD: ByteArray = "nyx-wake-state/3".toByteArray(Charsets.US_ASCII)
        internal val DAYS_AAD: ByteArray = "nyx-wake-days/1".toByteArray(Charsets.US_ASCII)
        private const val FIELD_LAYOUT = "layout"
        private const val FIELD_SLOTS = "slots"
        private const val FIELD_ID = "id"
        private const val FIELD_MUTE = "mute_until"
        private const val FIELD_DAYS = "days"
        private const val FIELD_CURSOR = "cursor"
        private const val FIELD_DAY = "day"
        private const val FIELD_INDEX = "index"
        private const val FIELD_PENDING = "pending"
        private const val FIELD_MAIN_DIAL = "main_dial_at"
        private const val DAY_MS = 86_400_000L
        private const val DAY_BYTES = AppConstants.Mailbox.TAGS_PER_DAY * AppConstants.Mailbox.TAG_BYTES
    }
}
