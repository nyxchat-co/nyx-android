package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.pay.CodeSource
import com.nyx.nyxchat.domain.pay.CodeStore
import com.nyx.nyxchat.domain.pay.FamilySlots
import com.nyx.nyxchat.domain.pay.FreeMonth
import com.nyx.nyxchat.domain.pay.FreeMonthState
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PayStateStore
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** What the issuer said to the hash of a free month's code. */
sealed interface TrialReply {
    /** The hash is kept, now or before. */
    data object Started : TrialReply

    /** The work was too light: the issuer asks for [bits] zero bits. */
    class MoreWork(val bits: Int) : TrialReply

    /** The issuer has no free month to give. */
    data object Gone : TrialReply

    /** A limit, a fault, or no route: try again later. */
    data object Later : TrialReply
}

fun interface TrialTransport {
    suspend fun post(h: String, nonce: Long): TrialReply
}

/**
 * `POST /v1/trial` (`docs/protocols/pay.md`, "Free month"): over Tor to the mediator's onion service, which hands the
 * path on to the issuer, and on the plain network to the issuer's own host. Only the hash and the nonce are sent.
 */
@Singleton
class PayTrialTransport @Inject constructor(
    private val http: PayHttp,
    private val onionHosts: OnionHosts,
    private val origin: PayIssuerOrigin,
) : TrialTransport {
    override suspend fun post(h: String, nonce: Long): TrialReply {
        val body = JSONObject().put("h", h).put("nonce", nonce).toString()
        val answer = http.send(PayRequest(onionHosts.hosts, ONION_PATH, origin.url?.let { it + CLEARNET_PATH }, body)) ?: return TrialReply.Later
        return when (answer.status) {
            204 -> TrialReply.Started
            404 -> TrialReply.Gone
            400 -> moreWork(answer.body)
            else -> TrialReply.Later
        }
    }

    private fun moreWork(body: String): TrialReply {
        val bits = try {
            JSONObject(body).optInt("pow_bits", 0)
        } catch (e: JSONException) {
            0
        }
        return if (bits > 0) TrialReply.MoreWork(bits) else TrialReply.Later
    }

    private companion object {
        const val ONION_PATH = "/pay/v1/trial"
        const val CLEARNET_PATH = "/v1/trial"
    }
}

/**
 * The free month of a build with no store. Tapping it keeps a code of the install's own, which nothing but the issuer
 * ever sees as its hash, and returns; the work and the request go on in the application's scope, over any number of
 * attempts. The code becomes the mark of the month ([PayCodeEntity.TRIAL]) only once the issuer has kept its hash, so
 * the engine never shows it a code it does not know. A lost answer is sent again as it was: the issuer answers a
 * known hash the same.
 */
@Singleton
class IssuerFreeMonth internal constructor(
    private val transport: TrialTransport,
    private val state: PayStateStore,
    private val prefs: AutoDownloadPreferences,
    private val codes: () -> CodeStore,
    private val issueNow: () -> IssueNow,
    private val refresh: () -> Unit,
    private val scope: CoroutineScope,
    private val newCode: CodeSource,
    private val clock: () -> Long,
    private val pause: suspend (Long) -> Unit,
    private val random: Random,
    private val solver: CoroutineDispatcher,
    private val startBits: Int,
) : FreeMonth {

    @Inject
    constructor(
        transport: TrialTransport,
        state: PayStateStore,
        prefs: AutoDownloadPreferences,
        codes: dagger.Lazy<CodeStore>,
        issueNow: dagger.Lazy<IssueNow>,
        observe: dagger.Lazy<ObserveSubscriptionUseCase>,
        @ApplicationScope scope: CoroutineScope,
        newCode: CodeSource,
    ) : this(transport, state, prefs, codes::get, issueNow::get, { observe.get().refresh() }, scope, newCode, System::currentTimeMillis, { delay(it) }, Random.Default, Dispatchers.Default.limitedParallelism(1), START_BITS)

    @Volatile
    private var gone = false

    private var job: Job? = null

    @Volatile
    private var sleeping = false

    /** A row of the month is read by the status from the wallet's facts; here a started month is no offer. */
    override suspend fun state(): FreeMonthState = when {
        codes().has(PayCodeEntity.TRIAL) -> FreeMonthState.NONE
        gone -> FreeMonthState.NONE
        pendingCode() != null -> FreeMonthState.STARTING
        else -> FreeMonthState.AVAILABLE
    }

    override fun start() {
        if (gone) return
        if (pendingCode() == null) prefs.putString(KEY_CODE, newCode.next())
        refresh()
        go()
    }

    /** At a connection: a wait that is over, which a sleeping device may have left running, is ended and the attempt made at once. */
    @Synchronized
    override fun resume() {
        if (gone || pendingCode() == null) return
        if (sleeping && (state.notBefore(NOT_BEFORE_KEY) ?: 0L) <= clock()) job?.cancel()
        go()
    }

    private fun pendingCode(): String? = prefs.getString(KEY_CODE)?.takeIf { it.isNotEmpty() }

    @Synchronized
    private fun go() {
        if (job?.isActive == true) return
        job = scope.launch { attempts() }
    }

    private suspend fun attempts() {
        try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The lock closes the database under the job; the code stays and the next connection takes it up
            if (!e.isLockRefusal()) Logger.w(TAG, "The free month was not started: ${e.javaClass.simpleName}")
        }
    }

    private suspend fun send() {
        val code = pendingCode() ?: return
        if (codes().has(PayCodeEntity.TRIAL)) {
            forget()
            return
        }
        val h = FamilySlots.hashHex(code)
        var bits = startBits
        while (true) {
            waitTurn()
            val nonce = solved(bits) ?: withContext(solver) { TrialWork.solve(h, bits) }.also { prefs.putString(KEY_NONCE, "$bits:$it") }
            when (val reply = transport.post(h, nonce)) {
                TrialReply.Started -> {
                    started(code)
                    return
                }
                TrialReply.Gone -> {
                    forget()
                    gone = true
                    refresh()
                    return
                }
                is TrialReply.MoreWork -> if (reply.bits in (bits + 1)..MAX_BITS) bits = reply.bits else retryLater()
                TrialReply.Later -> retryLater()
            }
        }
    }

    private suspend fun started(code: String) {
        codes().put(PayCodeEntity.TRIAL, code)
        forget()
        refresh()
        // Through the engine's own pass, which retries a limit and tries the real codes first
        issueNow().now()
    }

    /** Waits in short steps, each read against the wall clock, since a delay stops while the device sleeps; a date further off than the longest wait is pulled in. */
    private suspend fun waitTurn() {
        while (true) {
            val at = state.notBefore(NOT_BEFORE_KEY) ?: return
            val longest = clock() + RETRY_MIN_MS + RETRY_SPREAD_MS
            if (at > longest) state.setNotBefore(NOT_BEFORE_KEY, longest)
            val left = minOf(at, longest) - clock()
            if (left <= 0) return
            sleeping = true
            try {
                pause(minOf(left, STEP_MS))
            } finally {
                sleeping = false
            }
        }
    }

    private fun forget() {
        prefs.putString(KEY_CODE, "")
        prefs.putString(KEY_NONCE, "")
    }

    private fun retryLater() {
        state.setNotBefore(NOT_BEFORE_KEY, clock() + RETRY_MIN_MS + random.nextLong(RETRY_SPREAD_MS))
    }

    /** The nonce kept for the work of [bits], when an earlier attempt solved it and the request did not get through. */
    private fun solved(bits: Int): Long? {
        val kept = prefs.getString(KEY_NONCE)?.split(':') ?: return null
        return if (kept.size == 2 && kept[0].toIntOrNull() == bits) kept[1].toLongOrNull() else null
    }

    internal companion object {
        const val START_BITS = 22
        const val MAX_BITS = 28
        const val RETRY_MIN_MS = 10L * 60 * 1000
        const val RETRY_SPREAD_MS = 50L * 60 * 1000
        const val STEP_MS = 60L * 1000
        const val NOT_BEFORE_KEY = "trial"
        const val KEY_CODE = "pay_trial_code"
        const val KEY_NONCE = "pay_trial_nonce"
        private const val TAG = "FreeMonth"
    }
}
