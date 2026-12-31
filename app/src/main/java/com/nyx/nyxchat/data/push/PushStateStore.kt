package com.nyx.nyxchat.data.push

import android.content.Context
import android.util.AtomicFile
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the push state (`docs/protocols/push.md`) in `noBackupFilesDir/push/state`, sealed under
 * the push state key of [PushKeystore], an Android Keystore key that needs no user authentication.
 * No backup and no device transfer carries that directory, so a restored or transferred install
 * starts at the defaults; reading it needs no PIN and no Navia or SQLCipher key, so a push entry
 * point can read it before any key is open.
 *
 * The state is read once and kept in memory; every write goes to the file first. A state that
 * cannot be read stands for [PushState.UNREADABLE], and is replaced by the next write.
 *
 * Every call blocks on the file and the Keystore, so callers make them off the main thread.
 * Constructing this class touches nothing. Safe from any thread.
 */
@Singleton
class PushStateStore internal constructor(
    private val keystore: PushKeystore,
    noBackupDir: () -> File,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        keystore: PushKeystore,
    ) : this(keystore, { context.noBackupFilesDir })

    private companion object {
        const val TAG = "PushStateStore"
        const val PUSH_DIRECTORY = "push"
        const val STATE_FILE = "state"

        /** Binds the sealed bytes to what they are. */
        val AAD: ByteArray = "nyx-push-state/1".toByteArray(Charsets.US_ASCII)

        const val FIELD_ON = "on"
        const val FIELD_TRANSPORT = "transport"
        const val FIELD_TOKEN = "token"
        const val FIELD_P256DH = "p256dh"
        const val FIELD_AUTH = "auth"
        const val FIELD_VAPID = "vapid"
        const val FIELD_DISTRIBUTOR_LOST = "distributor_lost"
        const val FIELD_ENDPOINT_REFUSED = "endpoint_refused"
        const val FIELD_DECLINED = "declined_distributors"
        const val FIELD_APPROVED = "approved_distributor"
        const val FIELD_APPROVED_CERT = "approved_distributor_cert"
        const val FIELD_ENDPOINT_FAILURES = "endpoint_failures"
        const val FIELD_FIREBASE = "firebase_contacted"
        const val FIELD_PENDING_REGISTER = "pending_register"
        const val FIELD_REGISTER_REQUESTS = "register_requests"
        const val FIELD_PENDING_UNREGISTER = "pending_unregister"
        const val FIELD_REGISTERED_DAY = "registered_day"
        const val FIELD_REGISTERED_WAKES = "registered_wakes"
        const val FIELD_CURRENT_KEY = "current_key"
        const val FIELD_PREVIOUS_TRANSPORT = "previous_transport"
        const val FIELD_PENDING_LOGOUT_CLEAN_UP = "pending_logout_clean_up"
        const val FIELD_QUIET_UNTIL = "quiet_until"
        const val FIELD_SOLE_CHAT = "sole_chat"

        /** Read and never written. */
        const val FIELD_DISMISS_HELD = "dismiss_held"
    }

    private val directory: File by lazy { File(noBackupDir(), PUSH_DIRECTORY) }
    private val file: AtomicFile by lazy { AtomicFile(File(directory, STATE_FILE)) }

    private val lock = Any()

    /** The state as last read or written; null until the first call. */
    private var cached: PushState? = null

    /** The current state. */
    fun read(): PushState = synchronized(lock) { load() }

    /**
     * Writes what [transform] makes of the current state, when it changes it, and returns the
     * result.
     *
     * @throws IOException when the state could not be written; the state stays as it was
     */
    fun update(transform: (PushState) -> PushState): PushState = synchronized(lock) {
        val current = load()
        val next = transform(current)
        if (next != current) save(next)
        next
    }

    /** Deletes the state, so the next read starts at the defaults. */
    fun clear() {
        synchronized(lock) {
            file.delete()
            cached = null
        }
    }

    private fun load(): PushState {
        cached?.let { return it }
        val state = when {
            file.baseFile.exists() -> decode()
            else -> PushState()
        }
        cached = state
        return state
    }

    private fun decode(): PushState = try {
        val json = JSONObject(String(keystore.openState(file.readFully(), AAD), Charsets.UTF_8))
        PushState(
            on = json.getBoolean(FIELD_ON),
            transport = checkNotNull(PushTransportKind.fromWire(json.getString(FIELD_TRANSPORT))),
            token = json.optString(FIELD_TOKEN).takeIf { json.has(FIELD_TOKEN) },
            webPush = if (json.has(FIELD_P256DH)) WebPushKeys(json.getString(FIELD_P256DH), json.getString(FIELD_AUTH)) else null,
            vapid = json.optString(FIELD_VAPID).takeIf { json.has(FIELD_VAPID) },
            distributorLost = json.getBoolean(FIELD_DISTRIBUTOR_LOST),
            endpointRefused = json.getBoolean(FIELD_ENDPOINT_REFUSED),
            firebaseContacted = json.getBoolean(FIELD_FIREBASE),
            pendingRegister = json.getBoolean(FIELD_PENDING_REGISTER),
            registerRequests = json.getInt(FIELD_REGISTER_REQUESTS),
            pendingUnregister = json.getBoolean(FIELD_PENDING_UNREGISTER),
            registeredDay = if (json.has(FIELD_REGISTERED_DAY)) json.getLong(FIELD_REGISTERED_DAY) else null,
            registeredWakes = json.getJSONArray(FIELD_REGISTERED_WAKES).let { wakes ->
                (0 until wakes.length()).mapNotNull { PushWakeType.fromWire(wakes.getString(it)) }.toSet()
            },
            currentKey = DevicePushKeySlot.fromWire(json.optString(FIELD_CURRENT_KEY).takeIf { json.has(FIELD_CURRENT_KEY) }),
            previousTransport = PushTransportKind.fromWire(json.optString(FIELD_PREVIOUS_TRANSPORT).takeIf { json.has(FIELD_PREVIOUS_TRANSPORT) }),
            declinedDistributors = json.getJSONArray(FIELD_DECLINED).let { declined ->
                (0 until declined.length()).map { declined.getString(it) }.toSet()
            },
            approvedDistributor = json.optString(FIELD_APPROVED).takeIf { json.has(FIELD_APPROVED) },
            approvedDistributorCert = json.optString(FIELD_APPROVED_CERT).takeIf { json.has(FIELD_APPROVED_CERT) },
            endpointFailures = json.getInt(FIELD_ENDPOINT_FAILURES),
            pendingLogoutCleanUp = json.getBoolean(FIELD_PENDING_LOGOUT_CLEAN_UP),
            quietUntilMs = json.optLong(FIELD_QUIET_UNTIL),
            soleChat = json.optString(FIELD_SOLE_CHAT).takeIf { json.has(FIELD_SOLE_CHAT) },
        ).let { if (json.optBoolean(FIELD_DISMISS_HELD)) it.registeringAgain() else it }
    } catch (e: Exception) {
        // The type only: neither the file nor the Keystore failure is worth more, and the state
        // holds the token or the endpoint.
        Logger.w(TAG, "Push state unreadable (${e.javaClass.simpleName}); it reads as off until the next write")
        PushState.UNREADABLE
    }

    /**
     * A registration that carried more than one of today's does: it is asked for once more, so the mediator holds only what this build
     * sends. The next write drops the mark. Unlike [PushState.requestingRegister] it keeps an unregister that is still owed.
     */
    private fun PushState.registeringAgain(): PushState = copy(pendingRegister = true, registerRequests = registerRequests + 1)

    private fun save(state: PushState) {
        val json = JSONObject()
            .put(FIELD_ON, state.on)
            .put(FIELD_TRANSPORT, state.transport.wire)
            .put(FIELD_DISTRIBUTOR_LOST, state.distributorLost)
            .put(FIELD_ENDPOINT_REFUSED, state.endpointRefused)
            .put(FIELD_FIREBASE, state.firebaseContacted)
            .put(FIELD_PENDING_REGISTER, state.pendingRegister)
            .put(FIELD_REGISTER_REQUESTS, state.registerRequests)
            .put(FIELD_PENDING_UNREGISTER, state.pendingUnregister)
            .put(FIELD_REGISTERED_WAKES, JSONArray(state.registeredWakes.map { it.wire }))
            .put(FIELD_ENDPOINT_FAILURES, state.endpointFailures)
            .put(FIELD_DECLINED, JSONArray(state.declinedDistributors.toList()))
            .put(FIELD_PENDING_LOGOUT_CLEAN_UP, state.pendingLogoutCleanUp)
            .put(FIELD_QUIET_UNTIL, state.quietUntilMs)
        state.token?.let { json.put(FIELD_TOKEN, it) }
        state.webPush?.let { json.put(FIELD_P256DH, it.p256dh).put(FIELD_AUTH, it.auth) }
        state.vapid?.let { json.put(FIELD_VAPID, it) }
        state.registeredDay?.let { json.put(FIELD_REGISTERED_DAY, it) }
        state.currentKey?.let { json.put(FIELD_CURRENT_KEY, it.wire) }
        state.previousTransport?.let { json.put(FIELD_PREVIOUS_TRANSPORT, it.wire) }
        state.approvedDistributor?.let { json.put(FIELD_APPROVED, it) }
        state.approvedDistributorCert?.let { json.put(FIELD_APPROVED_CERT, it) }
        state.soleChat?.let { json.put(FIELD_SOLE_CHAT, it) }

        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Push state directory not created")
        val sealed = try {
            keystore.sealState(json.toString().toByteArray(Charsets.UTF_8), AAD)
        } catch (e: Exception) {
            throw IOException("Push state not sealed: ${e.javaClass.simpleName}")
        }
        val stream = file.startWrite()
        try {
            stream.write(sealed)
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
        cached = state
    }
}
