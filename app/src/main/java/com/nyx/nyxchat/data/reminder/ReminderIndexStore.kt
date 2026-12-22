package com.nyx.nyxchat.data.reminder

import android.content.Context
import android.util.AtomicFile
import com.nyx.nyxchat.data.push.PushKeystore
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderEntry
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.ReminderRepeat
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ReminderIndex] in `noBackupFilesDir/reminders/index`, sealed under the Keystore key the push
 * state uses ([PushKeystore]: no user authentication), so the closed app reads it before any PIN.
 * No backup carries that directory and the device wipe empties it.
 *
 * Read once and kept in memory; every write goes to the file first. A file that cannot be read
 * stands for an empty index, and the next unlock builds it again from the database.
 */
@Singleton
class ReminderIndexStore internal constructor(
    private val keystore: PushKeystore,
    noBackupDir: () -> File,
) : ReminderIndex {
    @Inject
    constructor(@ApplicationContext context: Context, keystore: PushKeystore) : this(keystore, { context.noBackupFilesDir })

    private data class State(val entries: Map<String, ReminderEntry> = emptyMap(), val mutedUntil: Long = 0L, val exactExplained: Boolean = false)

    private val file: AtomicFile by lazy { AtomicFile(File(File(noBackupDir(), DIRECTORY), INDEX_FILE)) }
    private val lock = Any()
    private var cached: State? = null

    override fun entries(): List<ReminderEntry> = synchronized(lock) { load().entries.values.toList() }

    override fun put(entry: ReminderEntry) = update { it.copy(entries = it.entries + (entry.messageId to entry)) }

    override fun remove(messageId: String) = update { it.copy(entries = it.entries - messageId) }

    override fun mutedUntil(): Long = synchronized(lock) { load().mutedUntil }

    override fun setMutedUntil(until: Long) = update { it.copy(mutedUntil = until) }

    override var exactExplained: Boolean
        get() = synchronized(lock) { load().exactExplained }
        set(value) = update { it.copy(exactExplained = value) }

    override fun clear() = synchronized(lock) {
        file.delete()
        cached = State()
    }

    private fun update(transform: (State) -> State) = synchronized(lock) {
        val next = transform(load())
        if (next != cached) save(next)
    }

    private fun load(): State = cached ?: (if (file.baseFile.exists()) decode() else State()).also { cached = it }

    private fun decode(): State = try {
        val json = JSONObject(String(keystore.openState(file.readFully(), AAD), Charsets.UTF_8))
        val rows = json.getJSONArray(FIELD_ENTRIES)
        State(
            entries = (0 until rows.length()).map { rows.getJSONObject(it) }.associate { row ->
                val id = row.getString(FIELD_ID)
                id to ReminderEntry(id, Reminder(row.getLong(FIELD_AT), ReminderRepeat.fromWire(row.getString(FIELD_REPEAT))), row.getLong(FIELD_FIRE_AT))
            },
            mutedUntil = json.getLong(FIELD_MUTED_UNTIL),
            exactExplained = json.getBoolean(FIELD_EXACT_EXPLAINED),
        )
    } catch (e: Exception) {
        // Unreadable stands for empty until the next unlock; nothing is logged, as the duress erase reads this too
        State()
    }

    private fun save(state: State) {
        val json = JSONObject()
            .put(
                FIELD_ENTRIES,
                JSONArray(
                    state.entries.values.map {
                        JSONObject().put(FIELD_ID, it.messageId).put(FIELD_AT, it.reminder.at).put(FIELD_REPEAT, it.reminder.repeat.wire).put(FIELD_FIRE_AT, it.fireAt)
                    },
                ),
            )
            .put(FIELD_MUTED_UNTIL, state.mutedUntil)
            .put(FIELD_EXACT_EXPLAINED, state.exactExplained)
        file.baseFile.parentFile?.mkdirs()
        val out = file.startWrite()
        try {
            out.write(keystore.sealState(json.toString().toByteArray(Charsets.UTF_8), AAD))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw if (e is IOException) e else IOException("The reminder index was not written", e)
        }
        cached = state
    }

    private companion object {
        const val DIRECTORY = "reminders"
        const val INDEX_FILE = "index"
        val AAD: ByteArray = "nyx-reminder-index/1".toByteArray(Charsets.US_ASCII)
        const val FIELD_ENTRIES = "entries"
        const val FIELD_ID = "id"
        const val FIELD_AT = "at"
        const val FIELD_REPEAT = "repeat"
        const val FIELD_FIRE_AT = "fire_at"
        const val FIELD_MUTED_UNTIL = "muted_until"
        const val FIELD_EXACT_EXPLAINED = "exact_explained"
    }
}
