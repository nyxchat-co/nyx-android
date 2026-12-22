package com.nyx.nyxchat.domain.security

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * The erase that follows a duress PIN, after the vault has crypto-erased the data keys
 * ([com.nyx.nyxchat.data.crypto.KeyVault.Unlock.Duress]). It leaves the app as if newly installed
 * and starts it on Welcome, with no note of an erase.
 *
 * In order: the key gate closed; the session closed the way the lock closes it, locally
 ([DuressSession], which on a phone is [AuthenticationStateManager.onLocked] and the bounded wait for its close); the traces in the
 * system ([DeviceTraces.clear]); the wipe ([DeviceWipe], and [DeviceTraces.clearAppData] if it
 * throws); the restart ([AppRestarter]), always last.
 *
 * It does not log out: a logout removes the push registration and so calls the mediator and
 * Firebase, and the duress erase makes no network call of its own. It leaves no marker either: no
 * [com.nyx.nyxchat.domain.transfer.ErasedNoticeStore] note, and no log line. A step that fails is
 * skipped without a trace; the restart still runs.
 *
 * It runs in the application scope under [NonCancellable], so nothing that ends the caller (a lock,
 * a screen closing) cancels it half way, and the caller waits for it. It takes no session lock of
 * its own: at the login it runs while the login holds `AuthenticationStateManager`'s session
 * mutex, and [AuthenticationStateManager.onLocked] takes none (it answers false when no session is
 * open).
 */
class DuressWipe @Inject constructor(
    private val keyGate: KeyGate,
    private val session: DuressSession,
    private val traces: DeviceTraces,
    private val wipe: DeviceWipe,
    private val restarter: AppRestarter,
    @ApplicationScope private val scope: CoroutineScope,
) : DuressResponse {
    override suspend fun run() {
        scope.async { erase() }.await()
    }

    private suspend fun erase() = withContext(NonCancellable) {
        try {
            step { keyGate.close() }
            step { session.close() }
            step { traces.clear() }
            try {
                wipe.wipe()
            } catch (e: Exception) {
                step { traces.clearAppData() }
            }
        } finally {
            restarter.restart()
        }
    }

    /** One step that may fail without ending the erase, and says nothing when it does. */
    private suspend fun step(action: suspend () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            // Nothing is logged: the erase leaves no sign of itself
        }
    }
}

/** Closes the open session for the duress erase and returns once it is closed or the wait for it ends. */
fun interface DuressSession {
    suspend fun close()
}

/** The session closed the way the lock closes it, locally; the close waits up to the inbound-handler wait of the socket, and a second more. */
class LockedDuressSession @Inject constructor(private val authState: AuthenticationStateManager) : DuressSession {
    override suspend fun close() {
        if (authState.onLocked()) {
            withTimeoutOrNull(AppConstants.WebSocket.SESSION_CLOSE_INBOUND_WAIT_MS + CLOSE_MARGIN_MS) { authState.awaitLockClose() }
        }
    }

    private companion object {
        const val CLOSE_MARGIN_MS = 1_000L
    }
}
