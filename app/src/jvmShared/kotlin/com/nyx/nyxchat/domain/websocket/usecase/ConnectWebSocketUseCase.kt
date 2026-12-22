package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Use case for connecting to WebSocket server. The connection is made only while the main socket
 * has a reason to be up ([MainSocketDemand]); the demand is read through a [dagger.Lazy] because it
 * reads the database, which the use case's builder must not touch before a PIN.
 */
class ConnectWebSocketUseCase
@Inject
constructor(
    private val webSocketRepository: WebSocketRepository,
    private val demand: dagger.Lazy<MainSocketDemand>,
) {
    companion object {
        private const val TAG = "ConnectWebSocketUseCase"
    }

    /** @param force connects whatever the demand says: a DID is about to be advertised that the demand does not know yet */
    suspend operator fun invoke(force: Boolean = false): Result<Unit> = try {
        if (force || wanted()) {
            Logger.d(TAG, "Connecting to WebSocket")
            webSocketRepository.connect()
        } else {
            Logger.d(TAG, "No main-bound receive DID - the main socket stays closed")
        }
        Result.Success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a throwable passed to Logger skips its sanitiser.
        Logger.e(TAG, "Failed to connect to WebSocket: ${e.javaClass.simpleName}")
        Result.Error(AppError.NetworkError("Failed to connect: ${e.message}"))
    }

    /** The demand, and true when it cannot be read: a socket is never refused on a guess. */
    private suspend fun wanted(): Boolean = try {
        demand.get()()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        true
    }
}
