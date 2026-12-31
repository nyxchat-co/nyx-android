package com.nyx.nyxchat.domain.transfer

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.websocket.usecase.DisconnectWebSocketUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * Takes this phone out of service after its account moved to another one, then restarts the app.
 *
 * In order: the logout's teardown ([AuthenticationStateManager.onLogout]: attachment transfers
 * stopped, the push registration removed, the key gate closed, the socket down, Navia closed,
 * notifications cleared), the socket once more, then the wipe ([DeviceWipe]), the note Welcome shows
 * after the restart ([ErasedNoticeStore]) and the restart ([AppRestarter]). A teardown step that
 * fails is logged and skipped: the wipe is what matters, and it works with the key gate closed.
 *
 * It runs in the application scope, so a lock, a screen closing or a cleared ViewModel cannot
 * cancel it half way: a half-erased phone is worse than either state. A failing wipe reaches the
 * caller and nothing restarts, so the screen can offer a retry.
 */
class RetireDeviceUseCase @Inject constructor(
    private val authState: AuthenticationStateManager,
    private val disconnectWebSocket: DisconnectWebSocketUseCase,
    private val wipe: DeviceWipe,
    private val erasedNotice: ErasedNoticeStore,
    private val restarter: AppRestarter,
    @com.nyx.nyxchat.di.ApplicationScope private val scope: CoroutineScope,
) {
    /** @param notice what Welcome says after the restart; a deleted account leaves none */
    suspend operator fun invoke(notice: WipeNotice? = WipeNotice.PhoneErased) {
        scope.async { retire(notice) }.await()
    }

    private suspend fun retire(notice: WipeNotice?) {
        try {
            authState.onLogout()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Logout teardown incomplete: ${e.javaClass.simpleName}")
        }
        try {
            disconnectWebSocket()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Socket not disconnected: ${e.javaClass.simpleName}")
        }
        wipe.wipe()
        if (notice != null) erasedNotice.mark(notice)
        restarter.restart()
    }

    private companion object {
        const val TAG = "RetireDevice"
    }
}
