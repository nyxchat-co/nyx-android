package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.backup.BackupArchive
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupKeySource
import com.nyx.nyxchat.domain.backup.BackupProgress
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.utils.logging.Logger
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** [BackupArchive] over [BackupExporter] and [BackupImporter]; turns what they throw into typed results. */
@Singleton
internal class BackupArchiveImpl @Inject constructor(
    private val exporter: BackupExporter,
    private val importer: BackupImporter,
) : BackupArchive,
    LinkArchive {

    suspend fun recoverInterruptedRestore() = importer.recoverInterruptedRestore()

    override suspend fun create(
        output: OutputStream,
        source: BackupKeySource,
        includeMedia: Boolean,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary> = try {
        BackupResult.Success(exporter.export(output, source, includeMedia, progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // The class only: a message could carry a path or a value.
        Logger.w(TAG, "Backup failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    override suspend fun restore(
        input: InputStream,
        source: BackupKeySource,
        progress: (BackupProgress) -> Unit,
    ): BackupResult<BackupSummary> = try {
        BackupResult.Success(importer.restore(input, source, progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackupException) {
        Logger.w(TAG, "Restore failed: ${e.failure.javaClass.simpleName}")
        BackupResult.Failed(e.failure)
    } catch (e: Throwable) {
        Logger.w(TAG, "Restore failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    override suspend fun createLink(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = try {
        BackupResult.Success(exporter.exportForLink(output, BackupKeySource.Session(key), progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Logger.w(TAG, "Link snapshot failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    override suspend fun restoreLink(input: InputStream, key: ByteArray, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = try {
        BackupResult.Success(importer.restoreFromLink(input, BackupKeySource.Session(key), progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackupException) {
        Logger.w(TAG, "Link restore failed: ${e.failure.javaClass.simpleName}")
        BackupResult.Failed(e.failure)
    } catch (e: Throwable) {
        Logger.w(TAG, "Link restore failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    override suspend fun createHistory(output: OutputStream, key: ByteArray, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = try {
        BackupResult.Success(exporter.exportHistory(output, BackupKeySource.Session(key), progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Logger.w(TAG, "History export failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    override suspend fun restoreHistory(input: InputStream, key: ByteArray, onTaken: () -> Unit, progress: (BackupProgress) -> Unit): BackupResult<BackupSummary> = try {
        BackupResult.Success(importer.restoreHistory(input, BackupKeySource.Session(key), onTaken, progress))
    } catch (e: CancellationException) {
        throw e
    } catch (e: BackupException) {
        Logger.w(TAG, "History restore failed: ${e.failure.javaClass.simpleName}")
        BackupResult.Failed(e.failure)
    } catch (e: Throwable) {
        Logger.w(TAG, "History restore failed: ${e.javaClass.simpleName}")
        BackupResult.Failed(BackupFailure.Io(e))
    }

    private companion object {
        const val TAG = "BackupArchive"
    }
}
