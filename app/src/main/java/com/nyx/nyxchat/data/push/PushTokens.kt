package com.nyx.nyxchat.data.push

import android.content.Context
import com.nyx.nyxchat.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every token operation of background delivery, one at a time (`docs/protocols/push.md`, "What a woken app does",
 * the push protocol): the token a registration carries, with the install's token reset before the first one,
 * its replacement after a refusal, and the deletion of the token and the Firebase Installation. It
 * is the one caller of [PushTokenClient], and it records in the push state what each call leaves at
 * Firebase.
 *
 * The install's token reset runs inside the first registration's token fetch, under the same lock,
 * and leaves an install marker. The marker sits in `noBackupFilesDir/push/`, which no backup and no
 * device transfer carries, so a restored or transferred install replaces its token before it
 * registers one, and never registers a token a restored Firebase Installation hands it. Nothing
 * resets the token before the push registrar needs one, so while the mediator lists no `push/1`
 * the app contacts no Firebase server.
 *
 * Every call can contact Firebase, so callers check [BackgroundDeliveryAvailability] and the switch
 * first. Constructing this class touches nothing.
 */
@Singleton
class PushTokens internal constructor(
    private val client: PushTokenClient,
    private val store: PushStateStore,
    private val ioDispatcher: CoroutineDispatcher,
    noBackupDir: () -> File,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        client: PushTokenClient,
        store: PushStateStore,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(client, store, ioDispatcher, { context.noBackupFilesDir })

    private companion object {
        const val PUSH_DIRECTORY = "push"
        const val INSTALL_MARKER = "install_marker"
    }

    private val mutex = Mutex()
    private val installMarker: File by lazy { File(File(noBackupDir(), PUSH_DIRECTORY), INSTALL_MARKER) }

    /**
     * The token a registration carries: the current one, fetched from FCM when there is none, and
     * recorded. At the first registration since the app was installed or restored, the install's
     * token is deleted and a fresh one fetched instead, and the install is marked once that went
     * through; a failure leaves it unmarked, so the next registration tries again.
     */
    suspend fun tokenForRegistration(): String = mutex.withLock {
        withContext(ioDispatcher) {
            if (!installMarker.isFile) {
                replaceLocked().also { writeInstallMarker() }
            } else {
                contacting { client.fetchToken() }.also(::record)
            }
        }
    }

    /** Deletes the token, fetches a fresh one and records it: the answer to a `forbidden` or `invalid` registration. */
    suspend fun replaceToken(): String = mutex.withLock { withContext(ioDispatcher) { replaceLocked() } }

    /**
     * Deletes the token and the Firebase Installation, when anything may have created them, and
     * records that nothing is left. Does nothing otherwise, so it never creates either.
     *
     * @throws Exception what a Firebase call throws; the state then still says there is something
     *   to delete, and the next call tries again
     */
    suspend fun deleteAll() {
        mutex.withLock {
            withContext(ioDispatcher) {
                if (!store.read().firebaseContacted) return@withContext
                client.deleteToken()
                client.deleteInstallation()
                // The token field holds the UnifiedPush endpoint while that is selected
                store.update { it.copy(token = if (it.transport == PushTransportKind.FCM) null else it.token, firebaseContacted = false) }
            }
        }
    }

    private suspend fun replaceLocked(): String {
        val token = contacting {
            client.deleteToken()
            client.fetchToken()
        }
        record(token)
        return token
    }

    /** Runs [call], which may create a token or a Firebase Installation, after recording that it may. */
    private suspend fun <T> contacting(call: suspend () -> T): T {
        store.update { it.copy(firebaseContacted = true) }
        return call()
    }

    /**
     * Records [token]; a token other than the one on record owes the mediator a registration while
     * background delivery is on. Off, a pending unregister stays as it is. While UnifiedPush is
     * selected the token field holds the endpoint, so the token is not recorded.
     */
    private fun record(token: String) {
        store.update { state ->
            when {
                state.transport != PushTransportKind.FCM || state.token == token -> state
                state.on -> state.copy(token = token).requestingRegister()
                else -> state.copy(token = token)
            }
        }
    }

    private fun writeInstallMarker() {
        installMarker.parentFile?.mkdirs()
        installMarker.createNewFile()
    }
}
