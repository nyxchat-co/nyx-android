package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.data.local.database.entity.MessageRecipientStatus
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import com.nyx.nyxchat.domain.repository.OnboardingRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.utils.isDiskFailure
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.memberNames
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/** A restore that stopped for a reason the caller can act on. */
internal class BackupException(val failure: BackupFailure) : Exception(failure::class.simpleName, (failure as? BackupFailure.Io)?.cause)

/**
 * Restores an archive onto a fresh install. Run it after the PIN is set, so the key gate is open.
 *
 * The stream is read once, in order, and nothing is trusted until its last byte has authenticated:
 *  - the rows go into one Room transaction that stays open until the END record, so a flipped
 *    byte, a cut stream or a bad row rolls every row back and none is ever visible;
 *  - media is staged in a private directory and moved into place only after the commit;
 *  - the navia entries and the settings are held and applied after the commit, settings last, and
 *    `setup_completed` last of all, so a half-restored install never passes `isSetupComplete()`;
 *  - the time of the newest message the archive held is kept ([RestoredHistory]), for the
 *    ratchet's `have_until`.
 *
 * Any failure after the first write undoes what was done (rows, navia keys, moved files, and the
 * settings and device epoch the restore wrote where there were none) and calls
 * [OnboardingRepository.clearAll]. A refusal before the first write (a wrong passphrase, a newer
 * archive, an install that is not fresh) changes nothing and leaves the PIN setup as it was.
 */
internal class BackupImporter(
    private val database: BackupDatabase,
    private val navia: BackupNaviaStore,
    private val diag: BackupDiag,
    private val crypto: BackupCrypto,
    private val fileFor: (String) -> File,
    private val prefs: BackupPrefsStore,
    private val userRepository: UserRepository,
    private val onboarding: OnboardingRepository,
    private val deviceEpoch: DeviceEpochRepository,
    private val marker: RestoreMarker,
    private val history: RestoredHistory,
    private val stagingRoot: () -> File,
    private val now: () -> Long,
    private val ioDispatcher: CoroutineDispatcher,
    /** Keeps the sweep of the files no row names away from a file until [releaseFile]. */
    private val holdFile: (String) -> Unit,
    private val releaseFile: (String) -> Unit,
    private val freeBytes: (File) -> Long = File::getUsableSpace,
    private val openStaged: (File) -> FileOutputStream = ::FileOutputStream,
) {
    /** The staging directories of the histories that are being filed now. */
    private val historiesUnderway = ConcurrentHashMap.newKeySet<String>()

    /**
     * Wipes what an interrupted restore left, if one did: the `restore_pending` flag is set and
     * setup never completed. Removes every Room row, the navia entries, media files, settings and
     * device epoch the restore journalled before writing them, and the staging directory; then
     * clears the flag. If the flag
     * is set but setup completed, only the flag goes. A wipe that fails leaves the flag set, so the
     * next call tries again. Called at the start of every restore; the onboarding flow calls it
     * once the PIN is set (the key gate is closed before that, so it cannot run earlier).
     */
    suspend fun recoverInterruptedRestore(): Unit = recover(beforeLink = false)

    private suspend fun recover(beforeLink: Boolean): Unit = withContext(NonCancellable + ioDispatcher) {
        if (!marker.isPending()) return@withContext
        if (userRepository.isSetupComplete()) {
            marker.clear()
            journalFile().delete()
            return@withContext
        }
        if (undoJournal(if (beforeLink) Rows.LINKED else Rows.ALL)) {
            stagingRoot().listFiles()?.forEach { it.deleteRecursively() }
            marker.clear()
        }
    }

    suspend fun restore(
        input: InputStream,
        source: BackupKeySource,
        progress: (BackupProgress) -> Unit,
    ): BackupSummary = read(input, source, link = false, progress)

    /** Files a link snapshot from the main device: no navia entries, and this device keeps its own mediator account and privacy level. */
    suspend fun restoreFromLink(input: InputStream, source: BackupKeySource, progress: (BackupProgress) -> Unit): BackupSummary = read(input, source, link = true, progress)

    /**
     * Files the history a main device hands over after linking: messages, reactions, recipients, previews and attachments, into a
     * device that is already set up. [HistoryFiling] says which of them it takes, so a history filed twice changes nothing; nothing
     * else of this device changes, and an archive that holds anything but those rows is refused whole.
     *
     * The database has one writer, so nothing slow is waited for while the rows hold it: the archive is first taken to a file, still
     * encrypted, and [onTaken] says that [input] has no more to give; its files are then decrypted and put in place, and only the
     * rows are read inside the transaction. A committed item therefore has its file, and a run that ends before the commit leaves
     * files no row names: they go here, or with the sweep after the next PIN where the process died.
     */
    suspend fun restoreHistory(input: InputStream, source: BackupKeySource, onTaken: () -> Unit, progress: (BackupProgress) -> Unit): BackupSummary = withContext(ioDispatcher) {
        if (!userRepository.isSetupComplete()) throw BackupException(BackupFailure.Io(IllegalStateException("No account to file the history under")))
        val staging = File(stagingRoot(), HISTORY_PREFIX + UUID.randomUUID())
        val archive = File(staging, "archive")
        val collected = Collected()
        val placed = ArrayList<String>()
        var filed = false
        var tracking = TrackingInputStream(input)

        suspend fun <T> readArchive(block: suspend (ArchiveReader) -> T): T = archive.inputStream().use { file ->
            tracking = TrackingInputStream(file)
            block(openHistory(tracking, source))
        }

        historiesUnderway += staging.name
        try {
            dropHistoriesLeftBehind()
            staging.mkdirs()
            takeWhole(tracking, archive) { progress(BackupProgress(tracking.count, 0)) }
            onTaken()

            var records = 0L
            val rowRecords = readArchive { reader ->
                stageFiles(reader, collected, staging) { progress(BackupProgress(tracking.count, reader.recordCount)) }.also { records = reader.recordCount }
            }
            val named = database.transaction { HistoryFiling.filesNamed(this) }
            for (name in collected.stagedNames) {
                val file = fileFor(name)
                if (name in named && file.exists()) continue
                placed += name
                holdFile(name)
                place(File(staging, name), file)
            }
            val run = currentCoroutineContext().job
            readArchive { reader ->
                // Ended by [run] only between two rows, or the rows could be in with nobody here to know it
                withContext(NonCancellable) {
                    database.transaction { collected.rows = fileRows(this, reader, rowRecords, collected.stagedNames, run) }
                    filed = true
                }
            }
            BackupSummary(records, collected.rows, collected.stagedNames.size, archive.length())
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            throw BackupException(classify(e, tracking, source))
        } finally {
            withContext(NonCancellable) { if (filed) dropUnnamed(placed) else placed.forEach { fileFor(it).delete() } }
            placed.forEach(releaseFile)
            staging.deleteRecursively()
            historiesUnderway -= staging.name
        }
    }

    /** What a history that was cut by the end of the process left in the staging directory. */
    private fun dropHistoriesLeftBehind() {
        stagingRoot().listFiles { file -> file.name.startsWith(HISTORY_PREFIX) && file.name !in historiesUnderway }?.forEach { it.deleteRecursively() }
    }

    /**
     * Copies [input] to [archive] to its end. The stream does not say how long it is, but the files in it are needed a second time,
     * decrypted, so it stops as soon as there is no room for as much again.
     */
    private suspend fun takeWhole(input: TrackingInputStream, archive: File, report: () -> Unit) {
        val buffer = ByteArray(ArchiveWriter.COPY_BUFFER_BYTES)
        archive.outputStream().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                if (freeBytes(archive.parentFile!!) < input.count + SPARE_BYTES) throw IOException("not enough space for a history")
                val read = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw StreamFailure(e)
                }
                if (read < 0) return
                out.write(buffer, 0, read)
                report()
            }
        }
    }

    private suspend fun openHistory(input: TrackingInputStream, source: BackupKeySource): ArchiveReader {
        val opened = try {
            crypto.decryptingStream(input, source)
        } catch (e: ArchiveAuthException) {
            throw ArchiveCorruptException("Header tag differs")
        } catch (e: IOException) {
            throw StreamFailure(e)
        }
        return ArchiveReader(opened.stream).also { readManifest(it) }
    }

    /** Decrypts the files of a history into [staging], and returns how many records of rows it holds. Its end is reached, so all of it is authentic. */
    private suspend fun stageFiles(reader: ArchiveReader, collected: Collected, staging: File, report: () -> Unit): Int {
        var rowRecords = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            when (val record = nextRecord(reader)) {
                is ArchiveReader.Record.End -> return rowRecords
                is ArchiveReader.Record.Media -> collected.stage(record, staging, openStaged)
                is ArchiveReader.Record.Data -> {
                    record.payload.fill(0)
                    if (record.type != RecordType.ROWS) throw ArchiveCorruptException("A history archive holds more than rows")
                    rowRecords++
                }
            }
            report()
        }
    }

    /** Files the [rowRecords] records of rows of a history, whose files [stagedNames] are in place, for as long as [run] goes on; how many rows were taken. */
    private suspend fun fileRows(db: RawSql, reader: ArchiveReader, rowRecords: Int, stagedNames: Set<String>, run: Job): Long {
        val inserter = RowInserter(db)
        val filing = HistoryFiling.into(db, now())
        var rows = 0L
        var left = rowRecords
        // The files follow the rows, and are not read again
        while (left > 0) {
            run.ensureActive()
            val record = nextRecord(reader) as? ArchiveReader.Record.Data ?: continue
            val decoded = RowCodec.decodeRecord(record.payload)
            if (ExportScope.HISTORY_TABLES.none { it.name == decoded.table }) throw ArchiveCorruptException("A history archive holds a table it should not")
            rows += inserter.insert(RowCodec.Decoded(decoded.table, filing.take(decoded)))
            record.payload.fill(0)
            left--
        }
        filing.settle(stagedNames)
        return rows
    }

    private fun nextRecord(reader: ArchiveReader): ArchiveReader.Record = try {
        reader.next()
    } catch (e: IOException) {
        throw StreamFailure(e)
    }

    /** Takes back the files of a history that no row names: those of messages it did not take. */
    private suspend fun dropUnnamed(names: List<String>) {
        if (names.isEmpty()) return
        try {
            val named = database.transaction { HistoryFiling.filesNamed(this) }
            names.filterNot { it in named }.forEach { fileFor(it).delete() }
        } catch (e: Exception) {
            Logger.w(TAG, "Files of a history are left to the sweep: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun read(
        input: InputStream,
        source: BackupKeySource,
        link: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupSummary = withContext(ioDispatcher) {
        recover(beforeLink = link)
        if (!isFreshInstall()) throw BackupException(BackupFailure.NotFreshInstall)
        val pin = onboarding.getPin()
        // A join taken up again after a restart opened its keys with the login, which leaves no PIN here
        if (pin.isNullOrEmpty() && !link) throw BackupException(BackupFailure.Io(IllegalStateException("PIN is not set")))

        val tracking = TrackingInputStream(input)
        val staging = File(stagingRoot(), "restore-${UUID.randomUUID()}")
        val undo = Undo()
        val collected = Collected()
        var writeStarted = false
        try {
            val opened = try {
                crypto.decryptingStream(tracking, source)
            } catch (e: ArchiveAuthException) {
                throw if (source is BackupKeySource.Passphrase) BackupException(BackupFailure.WrongPassphrase) else ArchiveCorruptException("Header tag differs")
            } catch (e: IOException) {
                throw StreamFailure(e)
            }
            val reader = ArchiveReader(opened.stream)
            val manifest = readManifest(reader)
            progress(BackupProgress(tracking.count, reader.recordCount))

            // From here something may be written. The flag is on disk before the first write, and
            // stays until setup has completed or everything written is undone.
            writeStarted = true
            stagingRoot().mkdirs()
            journalFile().delete()
            marker.set()
            staging.mkdirs()
            database.transaction {
                val db = this
                val inserter = RowInserter(db)
                while (true) {
                    val record = try {
                        reader.next()
                    } catch (e: IOException) {
                        throw StreamFailure(e)
                    }
                    when (record) {
                        is ArchiveReader.Record.End -> break
                        is ArchiveReader.Record.Media -> collected.stage(record, staging, openStaged)
                        is ArchiveReader.Record.Data -> {
                            when (record.type) {
                                RecordType.ROWS -> collected.rows += inserter.insert(RowCodec.decodeRecord(record.payload))
                                // The snapshot of a link carries no key: an entry in one is not from a main device
                                RecordType.NAVIA -> if (link) throw ArchiveCorruptException("A link snapshot holds a navia entry") else collected.navia += parseNavia(record.payload)
                                RecordType.PREFS -> collected.prefs = parsePrefs(record.payload, link)
                                else -> throw ArchiveCorruptException("Unexpected record")
                            }
                            record.payload.fill(0)
                        }
                    }
                    progress(BackupProgress(tracking.count, reader.recordCount))
                }
                collected.newestMessageMs = newestMessageMs(db)
                applyFixUps(db, collected.stagedNames, link)
            }
            undo.committed = true

            placeMedia(collected, staging)
            importNavia(collected.navia)
            history.set(collected.newestMessageMs)
            commitSettings(collected, manifest, link)
            marker.clear()
            journalFile().delete()
            progress(BackupProgress(tracking.count, reader.recordCount))
            diag.imported(failed = false)
            BackupSummary(reader.recordCount, collected.rows, collected.stagedNames.size, tracking.count)
        } catch (e: Throwable) {
            val failure = if (e is CancellationException) null else classify(e, tracking, source)
            if (failure != null) diag.imported(failed = true)
            if (writeStarted) {
                withContext(NonCancellable) {
                    // Rows only need undoing once committed; before that the transaction rolled back.
                    // The journal undoes navia keys and files, and the flag stays if any of it fails.
                    val rowsWritten = when {
                        !undo.committed -> Rows.NONE
                        link -> Rows.LINKED
                        else -> Rows.ALL
                    }
                    val undone = undoJournal(rowsWritten)
                    try {
                        onboarding.clearAll()
                    } catch (t: Exception) {
                        Logger.w(TAG, "Clearing onboarding data failed: ${t.javaClass.simpleName}")
                    }
                    // A device that is joining an account tries again from the code, with the PIN it already chose
                    if (link && !pin.isNullOrEmpty()) onboarding.setPin(pin)
                    if (undone) marker.clear()
                }
            }
            if (e is CancellationException) throw e
            throw BackupException(failure!!)
        } finally {
            staging.deleteRecursively()
            collected.navia.forEach { it.value.fill(0) }
        }
    }

    private fun journalFile(): File = File(stagingRoot(), JOURNAL)

    /**
     * Appends a line to the journal and syncs it, before the write it names. Both fields are
     * URL-encoded: a navia or settings key comes from the archive, which may spell it with a tab
     * or a line break, and that must stay one field of one line.
     */
    private fun journal(kind: String, a: String, b: String = "") {
        val file = journalFile()
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { out ->
            out.write("$kind\t${encodeField(a)}\t${encodeField(b)}\n".toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    /**
     * The time of the newest message the archive held, `0` when it held none: what a peer is told
     * to resend from. A scheduled message is not one yet, its time is still to come; one still
     * sending had not left, so it says nothing of what the peer sent since. Read before
     * [applyFixUps] turns `SENDING` into `FAILED`.
     */
    private suspend fun newestMessageMs(db: RawSql): Long = db.query("SELECT MAX(timestamp) FROM messages WHERE status NOT IN ('SCHEDULED', 'SENDING')") { c ->
        if (c.next() && !c.isNull(0)) c.long(0) else 0L
    }

    /** The rows an undo takes back. A device that is joining an account holds its link pair and that pair's session, which no snapshot brought. */
    private enum class Rows { NONE, LINKED, ALL }

    private suspend fun clearTables(rows: Rows): Boolean = try {
        when (rows) {
            Rows.NONE -> Unit
            Rows.LINKED -> database.transaction { ExportScope.LINK_TABLES.asReversed().forEach { if (it.name != "own_devices") execute("DELETE FROM ${it.name}") } }
            Rows.ALL -> database.clearAllTables()
        }
        true
    } catch (t: Exception) {
        Logger.w(TAG, "Clearing tables failed: ${t.javaClass.simpleName}")
        false
    }

    /**
     * Takes back what the journal names (and the [rows] of the database): navia entries,
     * placed media files, the settings the restore wrote where there were none (`P`) and the device epoch it wrote where there was none (`E`). A navia key that is
     * already gone counts as removed. Returns whether all of it was undone; the journal stays
     * otherwise. The restored history goes with the rows.
     */
    private suspend fun undoJournal(rows: Rows): Boolean {
        var ok = clearTables(rows)
        if (rows != Rows.NONE) {
            try {
                history.clear()
            } catch (t: Exception) {
                Logger.w(TAG, "Clearing the restored history failed: ${t.javaClass.simpleName}")
                ok = false
            }
        }
        val file = journalFile()
        if (file.isFile) {
            val lines = try {
                file.readLines(Charsets.UTF_8)
            } catch (t: IOException) {
                Logger.w(TAG, "Reading the restore journal failed: ${t.javaClass.simpleName}")
                return false
            }
            for (line in lines) {
                val parts = line.split('\t')
                if (parts.size < 3) continue
                // A line cut short by a crash mid-write, its write never begun, does not decode
                val first = decodeFieldOrNull(parts[1]) ?: continue
                val second = decodeFieldOrNull(parts[2]) ?: continue
                try {
                    when (parts[0]) {
                        "N" -> navia.remove(first, second)
                        "F" -> fileFor(first).delete()
                        // A setting the restore wrote where there was none: a mediator DID of the
                        // archive's phone would otherwise outlive the undo and name this install's
                        // mediator wrongly. Only a key an archive may carry: the journal is not
                        // trusted to name any other.
                        "P" -> if (isCarriedKey(first)) prefs.remove(listOf(first))
                        "E" -> deviceEpoch.clear()
                    }
                } catch (t: Exception) {
                    if (t.message?.contains("not found", ignoreCase = true) == true) continue
                    Logger.w(TAG, "Undoing a restore step failed: ${t.javaClass.simpleName}")
                    ok = false
                }
            }
        }
        if (ok) file.delete()
        return ok
    }

    private suspend fun isFreshInstall(): Boolean = !userRepository.isSetupComplete() && isEmpty("conversations") && isEmpty("contacts")

    private suspend fun isEmpty(table: String): Boolean = database.transaction { query("SELECT COUNT(*) FROM $table") { it.next() && it.long(0) == 0L } }

    /** Reads and checks the first record, which must be the manifest. */
    private suspend fun readManifest(reader: ArchiveReader): Manifest {
        // The key-check tag already passed, so a segment that fails now is damaged, not a wrong key.
        val first = try {
            reader.next()
        } catch (e: IOException) {
            throw StreamFailure(e)
        }
        if (first !is ArchiveReader.Record.Data || first.type != RecordType.MANIFEST) throw ArchiveCorruptException("Archive does not start with a manifest")
        val manifest = try {
            JSONObject(first.payload.toString(Charsets.UTF_8)).let {
                Manifest(
                    minReader = it.getInt("min_reader"),
                    appSchema = it.getInt("app_schema"),
                    deviceEpoch = it.optLong("device_epoch", 0L),
                )
            }
        } catch (e: JSONException) {
            throw ArchiveCorruptException("Manifest is not readable", e)
        }
        val localSchema = database.transaction { schemaVersion() }
        if (manifest.minReader > BackupExporter.MIN_READER || manifest.appSchema > localSchema) throw ArchiveTooNewException("Archive schema ${manifest.appSchema}")
        if (manifest.appSchema < 1) throw ArchiveCorruptException("Bad schema")
        // Schema 19 is the first with messages.wire_id and wire_sender_id. An older archive has none to read, and the
        // column would be filled with an empty id, which either fails on the unique (wire_sender_id, wire_id)
        // index or stores a message nothing can name. Nothing is live, so older archives are not read.
        if (manifest.appSchema < MIN_APP_SCHEMA) throw ArchiveCorruptException("Archive schema ${manifest.appSchema} is too old")
        return manifest
    }

    private class Manifest(val minReader: Int, val appSchema: Int, val deviceEpoch: Long)

    /** What the stream gave that is applied after the rows commit. */
    private class Collected {
        var rows = 0L
        var newestMessageMs = 0L
        val navia = ArrayList<NaviaItem>()
        var prefs: BackupPrefs = BackupPrefs()
        val stagedNames = LinkedHashSet<String>()
        val staged = ArrayList<File>()

        fun stage(media: ArchiveReader.Record.Media, staging: File, open: (File) -> FileOutputStream) {
            if (!MEDIA_NAME.matches(media.name)) throw ArchiveCorruptException("Bad media name")
            if (!stagedNames.add(media.name)) throw ArchiveCorruptException("Media repeated")
            val file = File(staging, media.name)
            open(file).use { out ->
                val buffer = ByteArray(ArchiveWriter.COPY_BUFFER_BYTES)
                try {
                    while (true) {
                        val read = try {
                            media.content.read(buffer)
                        } catch (e: IOException) {
                            throw StreamFailure(e)
                        }
                        if (read < 0) break
                        // A write failure here is the disk's: it passes as it is, and is not the archive's.
                        out.write(buffer, 0, read)
                    }
                } finally {
                    buffer.fill(0)
                }
                // The bytes reach the device before a row says they are there
                out.fd.sync()
            }
            staged += file
        }
    }

    private class NaviaItem(val category: String, val key: String, val value: ByteArray)

    /** Whether the rows committed, so that undoing them means clearing the tables. */
    private class Undo {
        var committed = false
    }

    /** The input stream failed while it was being read or decrypted. */
    private class StreamFailure(cause: IOException) : Exception(cause.javaClass.simpleName, cause)

    /** `u16 category length | category | u16 key length | key | u32 value length | value`. */
    private fun parseNavia(payload: ByteArray): NaviaItem = try {
        val data = java.io.DataInputStream(java.io.ByteArrayInputStream(payload))
        fun text(): String = ByteArray(data.readUnsignedShort()).also { data.readFully(it) }.toString(Charsets.UTF_8)
        val category = text()
        if (category !in NaviaCategory.CARRIED) throw ArchiveCorruptException("Unexpected navia category")
        val key = text()
        val length = data.readInt()
        if (length < 0 || length > data.available()) throw ArchiveCorruptException("Bad navia value length")
        NaviaItem(category, key, ByteArray(length).also { data.readFully(it) })
    } catch (e: java.io.EOFException) {
        throw ArchiveCorruptException("A navia record is cut short", e)
    }

    private fun parsePrefs(payload: ByteArray, link: Boolean): BackupPrefs = try {
        val json = JSONObject(payload.toString(Charsets.UTF_8))
        val strings = LinkedHashMap<String, String>()
        val longs = LinkedHashMap<String, Long>()
        val bools = LinkedHashMap<String, Boolean>()
        json.optJSONObject("strings")?.let { o -> o.memberNames().forEach { strings[it] = o.getString(it) } }
        json.optJSONObject("longs")?.let { o -> o.memberNames().forEach { longs[it] = o.getLong(it) } }
        json.optJSONObject("bools")?.let { o -> o.memberNames().forEach { bools[it] = o.getBoolean(it) } }
        if (link) {
            // This device keeps its own mediator account and its own privacy level
            strings.remove(BackupPrefKeys.MEDIATOR_DID)
            strings.remove(BackupPrefKeys.PRIVACY_LEVEL)
        }
        BackupPrefKeys.filter(BackupPrefs(strings, longs, bools))
    } catch (e: JSONException) {
        throw ArchiveCorruptException("The settings record is not readable", e)
    }

    /**
     * Settles what a restore cannot carry over, inside the same transaction as the rows:
     *  - `SENDING` becomes `FAILED`, for messages and for their recipients, and so does `AWAITING_SESSION`
     *    (the sessions it waited for are not carried);
     *  - an unfinished item (`PREPARING`, `ENCRYPTED`, `UPLOADING`) whose file did not arrive is
     *    dropped and its message fails; one whose file did arrive is kept, an upload starting over;
     *  - a download in progress starts over, and a finished received one whose file did not arrive
     *    can be fetched again; one with no blob id (a note to self keeps its items on this device
     *    only) has nothing to fetch and ends `EXPIRED`;
     *  - the restore count of every mailbox rises by one, so the mediator closes the phone that was
     *    restored from; a device being linked has only the mailbox of its own link pair.
     */
    private suspend fun applyFixUps(db: RawSql, restoredFiles: Set<String>, link: Boolean) {
        val failed = MessageStatus.FAILED.name
        val sending = MessageStatus.SENDING.name
        db.execute("UPDATE messages SET status = ? WHERE status = ?", listOf(failed, sending))
        db.execute("UPDATE message_recipients SET status = ? WHERE status = ?", listOf(failed, sending))
        // A copy that waited for a session waited on a session this device no longer has
        db.execute("UPDATE message_recipients SET status = ? WHERE status = ?", listOf(failed, MessageRecipientStatus.AWAITING_SESSION.name))
        if (!link) db.execute("UPDATE mailboxes SET gen = gen + 1")

        data class Item(val id: String, val messageId: String, val state: String, val file: String?, val hasBlob: Boolean)
        val items = ArrayList<Item>()
        db.query("SELECT id, message_id, transfer_state, local_file, blob_id FROM attachments") { c ->
            while (c.next()) items += Item(c.text(0), c.text(1), c.text(2), if (c.isNull(3)) null else c.text(3), !c.isNull(4))
        }
        for (item in items) {
            val hasFile = item.file != null && item.file in restoredFiles
            when (item.state) {
                "PREPARING", "ENCRYPTED", "UPLOADING" -> if (!hasFile) {
                    db.execute("DELETE FROM attachments WHERE id = ?", listOf(item.id))
                    // A scheduled message fails with no schedule and no time still to come, which would sit above everything sent after it
                    db.execute(
                        "UPDATE messages SET status = ?, scheduled_at = NULL, timestamp = MIN(timestamp, ?) WHERE id = ?",
                        listOf(failed, System.currentTimeMillis(), item.messageId),
                    )
                } else if (item.state == "UPLOADING") {
                    db.execute(
                        "UPDATE attachments SET transfer_state = 'ENCRYPTED', transferred_bytes = 0, upload_url = NULL WHERE id = ?",
                        listOf(item.id),
                    )
                }
                "DOWNLOADING" -> db.execute(
                    "UPDATE attachments SET transfer_state = 'REMOTE', transferred_bytes = 0, local_file = NULL WHERE id = ?",
                    listOf(item.id),
                )
                "AVAILABLE" -> if (!hasFile) {
                    val settled = if (item.hasBlob) "REMOTE" else "EXPIRED"
                    db.execute(
                        "UPDATE attachments SET transfer_state = '$settled', transferred_bytes = 0, local_file = NULL WHERE id = ?",
                        listOf(item.id),
                    )
                }
            }
        }
    }

    private fun placeMedia(collected: Collected, staging: File) {
        for (name in collected.stagedNames) {
            journal("F", name)
            place(File(staging, name), fileFor(name))
        }
    }

    private fun place(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (to.exists()) to.delete()
        if (!from.renameTo(to)) {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
    }

    private suspend fun importNavia(items: List<NaviaItem>) {
        try {
            for (category in NaviaCategory.CARRIED) {
                val entries = items.filter { it.category == category }
                if (entries.isEmpty()) continue
                entries.forEach { journal("N", category, it.key) }
                navia.importEntries(category, entries.map { NaviaEntry(it.key, it.value) })
            }
        } finally {
            items.forEach { it.value.fill(0) }
        }
    }

    /** `max(now, archived + 1)`, unless the archived epoch is absurd (more than a day ahead, or at the top of the range). */
    private fun restoredEpoch(archived: Long): Long {
        val current = now()
        if (archived >= Long.MAX_VALUE || archived > current + MAX_EPOCH_AHEAD_MS) return current
        return maxOf(current, archived + 1)
    }

    private suspend fun commitSettings(collected: Collected, manifest: Manifest, link: Boolean) {
        val carried = collected.prefs
        val displayName = carried.strings[BackupPrefKeys.DISPLAY_NAME]?.takeIf { it.isNotBlank() }
            ?: throw ArchiveCorruptException("The archive has no display name")
        val held = prefs.read()
        val answered = if (link) held.strings.keys.intersect(BackupPrefKeys.ASKED_IN_SETUP) else emptySet()
        // The new phone has no enrolled biometric key; the user turns it on again.
        val written = carried.copy(strings = carried.strings - answered, bools = carried.bools + (BackupPrefKeys.BIOMETRICS to false))
        // What the writes below add where there was nothing is journalled first, so an undo or a
        // recovery before the setup flag takes it back. A value that was there stays, overwritten.
        journalNewSettings(written, held)
        prefs.write(written)
        if (deviceEpoch.get() == null) journal("E", "")
        deviceEpoch.set(restoredEpoch(manifest.deviceEpoch))
        // The marker: saves the profile and sets `setup_completed`, last of all.
        userRepository.saveOnboardingProfile(displayName, carried.strings[BackupPrefKeys.AVATAR], false)
        onboarding.clearAll()
    }

    /**
     * Journals the key of each setting of [written] that the store holds no value for yet ([held]), as
     * [BackupPrefsStore.write] names it (the profile's display name and avatar are the profile's,
     * not written).
     */
    private suspend fun journalNewSettings(written: BackupPrefs, held: BackupPrefs) {
        val keys = written.strings.keys.filter { it != BackupPrefKeys.DISPLAY_NAME && it != BackupPrefKeys.AVATAR && it !in held.strings } +
            written.longs.keys.filter { it !in held.longs } +
            written.bools.keys.filter { it !in held.bools }
        for (key in keys.sorted()) journal("P", key)
    }

    private fun isCarriedKey(key: String) = BackupPrefKeys.isCarriedString(key) || BackupPrefKeys.isCarriedLong(key) || BackupPrefKeys.isCarriedBool(key)

    private fun encodeField(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun decodeFieldOrNull(value: String): String? = try {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun classify(e: Throwable, tracking: TrackingInputStream, source: BackupKeySource): BackupFailure = when (e) {
        is BackupException -> e.failure
        is ArchiveTooNewException -> BackupFailure.NewerSchema
        is ArchiveAuthException -> if (source is BackupKeySource.Passphrase) BackupFailure.WrongPassphrase else BackupFailure.Corrupt
        is ArchiveCorruptException -> BackupFailure.Corrupt
        // Only a failure of the input stream, with the source itself healthy, is a damaged archive.
        is StreamFailure -> if (tracking.failure != null) BackupFailure.Io(e.cause) else BackupFailure.Corrupt
        // A row the schema refuses is a bad archive; a full disk or any other database error is not.
        is SqlConstraintException -> BackupFailure.Corrupt
        else -> if (e.isDiskFailure()) BackupFailure.NoSpace else BackupFailure.Io(e)
    }

    /** Inserts decoded rows through bound statements, so a row's values are never put in a log line. */
    private class RowInserter(private val db: RawSql) {
        private class Column(val name: String, val notNull: Boolean, val hasDefault: Boolean, val type: String)

        private val columns = HashMap<String, List<Column>>()

        suspend fun insert(decoded: RowCodec.Decoded): Long {
            val table = decoded.table
            if (ExportScope.TABLES.none { it.name == table }) return 0
            val known = columns.getOrPut(table) { readColumns(table) }
            var count = 0L
            for (row in decoded.rows) {
                val used = known.filter { it.name in row || (it.notNull && !it.hasDefault) }
                val values = used.map { column ->
                    val value = if (column.name in row) row[column.name] else zeroOf(table, column)
                    when (value) {
                        null -> if (column.notNull) throw ArchiveCorruptException("A required column is empty") else null
                        is Long, is Double, is String, is ByteArray -> value
                        else -> throw ArchiveCorruptException("Unexpected value type")
                    }
                }
                db.execute("INSERT INTO $table (${used.joinToString(",") { it.name }}) VALUES (${used.joinToString(",") { "?" }})", values)
                count++
            }
            return count
        }

        /** What a column an older archive lacks gets: the default in [KNOWN_DEFAULTS], else the type's zero. */
        private fun zeroOf(table: String, column: Column): Any = KNOWN_DEFAULTS[table to column.name] ?: when (column.type.uppercase()) {
            "INTEGER" -> 0L
            "BLOB" -> ByteArray(0)
            else -> ""
        }

        private suspend fun readColumns(table: String): List<Column> {
            val list = ArrayList<Column>()
            // The columns of table_info: cid, name, type, notnull, dflt_value, pk
            db.query("PRAGMA table_info($table)") { c ->
                while (c.next()) list += Column(c.text(1), c.long(3) == 1L, !c.isNull(4), c.text(2))
            }
            return list
        }
    }

    /** Remembers the last failure of the source, so a dropped connection is not mistaken for a damaged archive. */
    private class TrackingInputStream(input: InputStream) : FilterInputStream(input) {
        var failure: IOException? = null
            private set
        var count: Long = 0
            private set

        override fun read(): Int = guard { super.read() }.also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = guard { super.read(b, off, len) }.also { if (it > 0) count += it }

        private inline fun <T> guard(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            failure = e
            throw e
        }
    }

    companion object {
        /** Defaults of NOT NULL columns that Room does not declare in SQL but the app's entities carry. */
        private val KNOWN_DEFAULTS = mapOf(("conversations" to "status") to "ACTIVE")
        private const val MIN_APP_SCHEMA = 19
        private const val JOURNAL = "journal.txt"
        private const val HISTORY_PREFIX = "history-"

        /** What a history leaves free on the disk, for its rows and for the rest of the device. */
        private const val SPARE_BYTES = 64L * 1024 * 1024
        private const val TAG = "BackupImporter"
        private const val MAX_EPOCH_AHEAD_MS = 24L * 60 * 60 * 1000
        private val MEDIA_NAME = Regex("^[A-Za-z0-9_-]{1,64}\\.nyxb$")
    }
}
