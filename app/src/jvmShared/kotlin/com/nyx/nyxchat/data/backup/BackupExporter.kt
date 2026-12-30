package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Writes the archive: manifest, rows table by table in foreign-key order, navia entries, prefs,
 * then the media files, then END.
 *
 * What is carried is decided by [ExportScope] alone. The row reading runs in one read snapshot so
 * the tables agree with each other; media is streamed from the files, byte for byte, never a
 * `.part`. Nothing is held in memory beyond one record, and every navia value is wiped once written.
 *
 * A backup file, and only that, is written around damaged rows of the message tables ([TableSpec.mayBeLost]):
 * it holds what reads and nothing that hangs off a row it left out, and its summary says so. A transfer erases
 * the phone it leaves, so it fails instead, as does damage anywhere else.
 */
internal class BackupExporter(
    private val database: BackupDatabase,
    private val navia: BackupNaviaStore,
    private val diag: BackupDiag,
    private val crypto: BackupCrypto,
    private val fileFor: (String) -> File,
    private val prefs: BackupPrefsStore,
    private val deviceEpoch: DeviceEpochRepository,
    private val appVersionCode: Int,
    private val now: () -> Long,
    private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun export(
        output: OutputStream,
        source: BackupKeySource,
        includeMedia: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupSummary = write(output, source, includeMedia, link = false, history = false, progress)

    /** The snapshot a new linked device is set up from: contacts, chats and settings, no messages and no secrets. */
    suspend fun exportForLink(output: OutputStream, source: BackupKeySource, progress: (BackupProgress) -> Unit): BackupSummary = write(output, source, includeMedia = false, link = true, history = false, progress)

    /** The messages and files a linked device did not get in its snapshot, for the LAN transfer to a device that asked: no secret and no setting. */
    suspend fun exportHistory(output: OutputStream, source: BackupKeySource, progress: (BackupProgress) -> Unit): BackupSummary = write(output, source, includeMedia = true, link = false, history = true, progress)

    private suspend fun write(
        output: OutputStream,
        source: BackupKeySource,
        includeMedia: Boolean,
        link: Boolean,
        history: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupSummary = withContext(ioDispatcher) {
        val counting = CountingOutputStream(output)
        var writer: ArchiveWriter? = null
        val carried = ArrayList<Pair<String, NaviaEntry>>()
        var pendingWhistles: List<NaviaEntry> = emptyList()
        try {
            // The header goes out first, so a peer waiting on the channel sees bytes at once.
            val encrypting = crypto.encryptingStream(counting, source)
            val archiveWriter = ArchiveWriter(encrypting).also { writer = it }
            // Navia is read first, off the database snapshot: the pending whistles only to learn
            // their DIDs, the carried categories to write after the rows.
            pendingWhistles = navia.exportEntries(NaviaCategory.PENDING_WHISTLES)
            val pendingValues = pendingWhistles.map { it.value }
            // Read for the DID each value names (a key is a digest of it); the category is never written
            val whistleAccounts = navia.exportEntries(NaviaCategory.WHISTLE_ACCOUNTS)
            val whistleAccountDids = try {
                whistleAccounts.map { ExportScope.whistleAccountDid(it.value) }
            } finally {
                whistleAccounts.forEach { it.value.fill(0) }
            }
            if (!link && !history) {
                for (category in NaviaCategory.CARRIED) {
                    navia.exportEntries(category).forEach { carried += category to it }
                }
            }

            var rows = 0L
            var mediaNames: Set<String> = emptySet()
            // Looked for ahead of the export's transaction: after a damaged page its connection reads nothing more
            val backupFile = source is BackupKeySource.Passphrase && !link && !history
            val salvage = if (backupFile) salvage() else null

            fun report() = progress(BackupProgress(counting.count, archiveWriter.recordCount))

            database.transaction {
                val pendingConnections = carried.filter { it.first == NaviaCategory.PENDING_CONNECTIONS }.map { it.second.value }
                val loaded = ExportScope.load(this, pendingValues, whistleAccountDids, pendingConnections, prefs.read().strings[BackupPrefKeys.MEDIATOR_DID])
                val scope = if (link) {
                    loaded.link()
                } else if (history) {
                    loaded.history()
                } else {
                    loaded
                }
                archiveWriter.writeRecord(RecordType.MANIFEST, manifest(this, scope, includeMedia, link || history, salvage))
                report()
                for (table in scope.tables) {
                    rows += writeTable(this, archiveWriter, scope, table, salvage, ::report)
                }
                var naviaEntries = 0
                for ((category, entry) in carried) {
                    if (!scope.keepNaviaEntry(category, entry.key, entry.value)) continue
                    val record = naviaRecord(category, entry.key, entry.value)
                    try {
                        archiveWriter.writeRecord(RecordType.NAVIA, record)
                    } finally {
                        record.fill(0)
                    }
                    naviaEntries++
                }
                if (naviaEntries > 0) report()
                if (!history) {
                    archiveWriter.writeRecord(RecordType.PREFS, prefsRecord(link))
                    report()
                }
                if (includeMedia) mediaNames = salvage?.files ?: attachmentFileNames(this, history)
            }

            var mediaFiles = 0
            if (includeMedia) {
                for (name in mediaNames.sorted()) {
                    val file = exportableFile(name) ?: continue
                    file.inputStream().use { input ->
                        archiveWriter.writeMedia(name, file.length(), ReportingInputStream(input, ::report))
                    }
                    mediaFiles++
                    report()
                }
            }
            val records = archiveWriter.recordCount
            archiveWriter.finish()
            writer = null
            progress(BackupProgress(counting.count, records))
            diag.exported(failed = false)
            BackupSummary(records = records, rows = rows, mediaFiles = mediaFiles, bytes = counting.count, incomplete = salvage != null)
        } catch (e: Throwable) {
            if (e !is CancellationException) diag.exported(failed = true)
            writer?.abort()
            throw e
        } finally {
            carried.forEach { it.second.value.fill(0) }
            pendingWhistles.forEach { it.value.fill(0) }
        }
    }

    /** The damaged tables a backup file is written around, or null when they all read. */
    private suspend fun salvage(): Salvage? {
        val readable = HashMap<String, LongArray>()
        val rows = DamagedRows(database)
        for (table in ExportScope.TABLES) {
            if (!table.mayBeLost) continue
            val left = rows.readable(table.name) ?: continue
            // Without one message there is no backup of the chats to speak of
            if (table.name == MESSAGES && left.isEmpty()) throw ExportScopeException("No message can be read")
            readable[table.name] = left
        }
        if (readable.isEmpty()) return null
        Logger.w(TAG, "Part of the database could not be read; the backup file leaves it out")
        return Salvage(readable)
    }

    /** An export around damage: the rows of each damaged table that read, and what was written, for the rows that hang off it. */
    private class Salvage(val readable: Map<String, LongArray>) {
        private val written = HashMap<String, HashSet<String>>()

        /** The attachment files the written items name, as [ExportScope.ATTACHMENT_FILES_SQL] does for a whole database. */
        val files = LinkedHashSet<String>()

        fun hasParent(parent: ParentRow, row: Map<String, Any?>): Boolean = written[parent.table]?.contains(row[parent.column] as? String) == true

        fun note(table: String, row: Map<String, Any?>) {
            if (table != MESSAGES && table != ATTACHMENTS) return
            written.getOrPut(table) { HashSet() }.add(row["id"] as String)
            if (table != ATTACHMENTS) return
            (row["local_file"] as? String)?.let { files.add(it) }
            (row["source_uri"] as? String)?.takeIf { ':' !in it }?.let { files.add(it) }
        }
    }

    private suspend fun attachmentFileNames(sql: RawSql, history: Boolean): Set<String> {
        val names = LinkedHashSet<String>()
        sql.query(if (history) ExportScope.HISTORY_FILES_SQL else ExportScope.ATTACHMENT_FILES_SQL) { cursor ->
            while (cursor.next()) if (!cursor.isNull(0)) names.add(cursor.text(0))
        }
        return names
    }

    /** The file [name] names, when it is a finished attachment file that exists; never a `.part`. */
    private fun exportableFile(name: String): File? {
        if (name.endsWith(PART_SUFFIX)) return null
        val file = try {
            fileFor(name)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (!file.isFile) return null
        if (!ArchiveWriter.fitsRecord(name.toByteArray(Charsets.UTF_8).size, file.length())) return null
        return file
    }

    private suspend fun writeTable(sql: RawSql, writer: ArchiveWriter, scope: ExportScope, table: TableSpec, salvage: Salvage?, report: () -> Unit): Long {
        val parent = table.parent?.takeIf { salvage != null }
        // A child's condition is a subquery over its parent table, which would run into that table's damaged pages
        val where = table.where.takeIf { parent == null }
        val readable = salvage?.readable?.get(table.name)
        val selects: List<Pair<String, List<Any?>>> = if (readable == null) {
            listOf("SELECT * FROM ${table.name}" + (where?.let { " WHERE $it" } ?: "") + " ORDER BY rowid" to emptyList())
        } else {
            // Looked up by rowid: a scan would step onto the damaged pages between the rows that read
            readable.asList().chunked(MAX_LOOKUPS).map { rowids ->
                val marks = rowids.joinToString(",") { "?" }
                "SELECT * FROM ${table.name} NOT INDEXED WHERE rowid IN ($marks)" + (where?.let { " AND ($it)" } ?: "") + " ORDER BY rowid" to rowids
            }
        }
        var written = 0L
        var chunk = JSONArray()
        var chunkBytes = 0L
        fun flush() {
            if (chunk.length() == 0) return
            writer.writeRecord(RecordType.ROWS, RowCodec.encodeRecord(table.name, chunk))
            chunk = JSONArray()
            chunkBytes = 0
            report()
        }
        for ((select, args) in selects) {
            sql.query(select, args) { cursor ->
                while (cursor.next()) {
                    val read = RowCodec.readRow(cursor)
                    if (!scope.keepRow(table, read)) continue
                    if (parent != null && salvage?.hasParent(parent, read) != true) continue
                    salvage?.note(table.name, read)
                    val row = if (table.blanked.isEmpty()) read else read.mapValues { (column, value) -> value.takeIf { column !in table.blanked } }
                    chunk.put(RowCodec.encodeRow(row))
                    chunkBytes += estimate(row)
                    written++
                    if (chunk.length() >= MAX_ROWS_PER_RECORD || chunkBytes >= MAX_RECORD_BYTES) flush()
                }
            }
        }
        flush()
        return written
    }

    private fun estimate(row: Map<String, Any?>): Long = row.entries.sumOf { (column, value) ->
        column.length + 8L + when (value) {
            is String -> value.length.toLong()
            is ByteArray -> value.size * 4L / 3 + 16
            else -> 20L
        }
    }

    private suspend fun manifest(sql: RawSql, scope: ExportScope, includeMedia: Boolean, link: Boolean, salvage: Salvage?): ByteArray {
        val counts = JSONObject()
        for (table in scope.tables) {
            // No reader needs the counts, and these cannot be taken around damage
            if (salvage != null && (table.parent != null || table.name in salvage.readable)) continue
            val count = "SELECT COUNT(*) FROM ${table.name}" + (table.where?.let { " WHERE $it" } ?: "")
            sql.query(count) { cursor -> if (cursor.next()) counts.put(table.name, cursor.long(0)) }
        }
        return JSONObject()
            .put("format", ArchiveHeader.FORMAT)
            .put("min_reader", MIN_READER)
            .put("app_schema", sql.schemaVersion())
            .put("app_version_code", appVersionCode)
            .put("created_at", now())
            // A new device has an account of its own: it takes none of this one's epoch
            .put("device_epoch", if (link) 0L else deviceEpoch.get() ?: 0L)
            .put("counts", counts)
            .put("has_media", includeMedia)
            .toString().toByteArray(Charsets.UTF_8)
    }

    /** `u16 category length | category | u16 key length | key | u32 value length | value`, the value as raw bytes. */
    private fun naviaRecord(category: String, key: String, value: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(value.size + 64)
        val data = java.io.DataOutputStream(out)
        for (text in listOf(category, key)) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            data.writeShort(bytes.size)
            data.write(bytes)
        }
        data.writeInt(value.size)
        data.write(value)
        data.flush()
        return out.toByteArray().also { out.reset() }
    }

    private suspend fun prefsRecord(link: Boolean): ByteArray {
        val carried = BackupPrefKeys.filter(prefs.read())
        // A new device keeps its own mediator account and never runs below its own privacy level
        val snapshot = if (link) carried.copy(strings = carried.strings - BackupPrefKeys.MEDIATOR_DID - BackupPrefKeys.PRIVACY_LEVEL, bools = carried.bools - BackupPrefKeys.BIOMETRICS) else carried
        return JSONObject()
            .put("strings", JSONObject(snapshot.strings))
            .put("longs", JSONObject(snapshot.longs))
            .put("bools", JSONObject(snapshot.bools))
            .toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        const val MIN_READER = 1
        const val PART_SUFFIX = ".part"
        private const val MAX_ROWS_PER_RECORD = 500
        private const val MAX_RECORD_BYTES = 512L * 1024
        private const val MAX_LOOKUPS = 500
        private const val MESSAGES = "messages"
        private const val ATTACHMENTS = "attachments"
        private const val TAG = "BackupExporter"
    }
}

/** Counts the bytes that pass through, which are the archive's ciphertext. */
internal class CountingOutputStream(private val out: OutputStream) : OutputStream() {
    var count: Long = 0
        private set

    override fun write(b: Int) {
        out.write(b)
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        count += len
    }

    override fun flush() = out.flush()

    override fun close() = out.close()
}

/** Calls [onRead] about every megabyte that passes through, so a large file reports progress. */
private class ReportingInputStream(input: InputStream, private val onRead: () -> Unit) : FilterInputStream(input) {
    private var sinceReport = 0L

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val read = super.read(b, off, len)
        if (read > 0) {
            sinceReport += read
            if (sinceReport >= REPORT_EVERY_BYTES) {
                sinceReport = 0
                onRead()
            }
        }
        return read
    }

    private companion object {
        const val REPORT_EVERY_BYTES = 1024L * 1024
    }
}
