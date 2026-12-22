package com.nyx.nyxchat.data.diag

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.PowSolver
import com.nyx.nyxchat.data.tor.TorBridgeStore
import com.nyx.nyxchat.data.tor.TorController
import com.nyx.nyxchat.data.tor.TorEngineException
import com.nyx.nyxchat.data.tor.TorHold
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.tor.TorNotRunningException
import com.nyx.nyxchat.data.tor.TorStatus
import com.nyx.nyxchat.domain.diag.model.DiagUpload
import com.nyx.nyxchat.domain.tor.LevelNotChosenException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends the one sealed report (`diagnostics-2026-12-12.md`, section 4). The report is an age file that only the support
 * key opens, queued as `files/diag/<id>.age`; it goes out only because the person pressed the button, never on a timer or after a
 * crash. The upload is `PUT /diag/v1/reports/<id>` to the mediator's onion address over Tor,
 * on an isolation key of its own that no socket shares, behind the proof of work of `GET /diag/v1/challenge` over the
 * text `diag:<id>`, after a random wait of up to two minutes. There is no clearnet fallback:
 * a pass that finds Tor not ready leaves the report queued, and the screen says so.
 *
 * It holds no key and opens no database, so a pass can run in a process nobody unlocked.
 */
@Singleton
class DiagUploader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tor: TorController,
    private val bridges: TorBridgeStore,
    private val torHttp: TorHttp,
    private val onionHosts: OnionHosts,
    private val pow: PowSolver,
) {
    private val dir = File(context.filesDir, "diag")
    private val _state = MutableStateFlow<DiagUpload>(queuedFile()?.let { DiagUpload.Queued(codeOf(it.nameWithoutExtension), false) } ?: DiagUpload.Idle)
    val state: StateFlow<DiagUpload> = _state.asStateFlow()

    /** Keeps [report] and schedules its upload. */
    fun enqueue(report: SealedReport) {
        dir.mkdirs()
        File(dir, "${report.id}$SUFFIX").writeBytes(report.ciphertext)
        _state.value = DiagUpload.Queued(report.displayId, false)
        val wait = SecureRandom().nextInt(MAX_WAIT_S + 1)
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<DiagUploadWorker>()
                .setInitialDelay(wait.toLong(), TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_S, TimeUnit.SECONDS)
                .build(),
        )
    }

    /** True when the queue is empty or the report went out or was refused for good; false when it should be tried again. */
    suspend fun upload(): Boolean {
        val file = queuedFile() ?: return true
        val id = file.nameWithoutExtension
        val code = codeOf(id)
        val answer = try {
            send(id, file.readBytes())
        } catch (e: IOException) {
            Answer.RETRY
        } catch (e: TorNotRunningException) {
            Answer.RETRY
        } catch (e: TorEngineException) {
            Answer.RETRY
        } catch (e: LevelNotChosenException) {
            Answer.RETRY
        } finally {
            withContext(NonCancellable) { tor.release(TorHold.DIAG) }
        }
        when (answer) {
            Answer.DONE -> {
                file.delete()
                _state.value = DiagUpload.Sent(code)
            }
            Answer.REFUSED -> {
                file.delete()
                _state.value = DiagUpload.Idle
            }
            Answer.RETRY -> _state.value = DiagUpload.Queued(code, true)
        }
        return answer != Answer.RETRY
    }

    private suspend fun send(id: String, report: ByteArray): Answer {
        val hosts = onionHosts.hosts
        if (hosts.isEmpty()) return Answer.RETRY
        tor.start(bridges::choice, TorHold.DIAG)
        if (withTimeoutOrNull(READY_MS) { tor.status.first { it == TorStatus.Ready } } == null) return Answer.RETRY
        val key = "nyx-diag-" + ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val client = torHttp.builder(key).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build()
        try {
            for (host in hosts) {
                val answer = put(client, host, id, report)
                if (answer != Answer.RETRY) return answer
            }
            return Answer.RETRY
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            torHttp.release(key)
        }
    }

    private suspend fun put(client: OkHttpClient, host: String, id: String, report: ByteArray): Answer {
        val challenge = withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url("http://$host/diag/v1/challenge").build()).execute().use { response ->
                if (response.isSuccessful) response.body.string() else null
            }
        } ?: return Answer.RETRY
        val nonceText: String
        val bits: Int
        try {
            JSONObject(challenge).let {
                nonceText = it.getString("nonce")
                bits = it.getInt("bits")
            }
        } catch (e: JSONException) {
            return Answer.RETRY
        }
        if (bits !in 0..MAX_BITS) return Answer.RETRY
        val counter = pow.solve(Base64.getUrlDecoder().decode(nonceText), "diag:$id", bits)
        val request = Request.Builder()
            .url("http://$host/diag/v1/reports/$id")
            .header("Diag-Pow", "$nonceText.$counter")
            .put(report.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        return withContext(Dispatchers.IO) {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    CREATED, CONFLICT -> Answer.DONE
                    BAD_REQUEST, TOO_LARGE -> Answer.REFUSED
                    else -> Answer.RETRY
                }
            }
        }
    }

    private fun queuedFile(): File? = dir.listFiles { file -> file.name.endsWith(SUFFIX) }?.firstOrNull()

    private fun codeOf(id: String) = id.chunked(CODE_GROUP).joinToString("-")

    private enum class Answer { DONE, REFUSED, RETRY }

    private companion object {
        const val SUFFIX = ".age"
        const val WORK = "diag_upload"
        const val MAX_WAIT_S = 120
        const val BACKOFF_S = 60L
        const val READY_MS = 150_000L
        const val CALL_TIMEOUT_S = 120L
        const val KEY_BYTES = 8
        const val MAX_BITS = 28
        const val CODE_GROUP = 5
        const val CREATED = 201
        const val CONFLICT = 409
        const val BAD_REQUEST = 400
        const val TOO_LARGE = 413
    }
}

/** The job that runs one pass of [DiagUploader]. It has no input; the queued file is the report. */
class DiagUploadWorker(
    context: Context,
    params: WorkerParameters,
    private val uploader: dagger.Lazy<DiagUploader>,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (uploader.get().upload()) Result.success() else Result.retry()
}

/** Builds [DiagUploadWorker]; every other class name is left to the next factory. */
@Singleton
class DiagUploadWorkerFactory @Inject constructor(
    private val uploader: dagger.Lazy<DiagUploader>,
) : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = when (workerClassName) {
        DiagUploadWorker::class.java.name -> DiagUploadWorker(appContext, workerParameters, uploader)
        else -> null
    }
}
