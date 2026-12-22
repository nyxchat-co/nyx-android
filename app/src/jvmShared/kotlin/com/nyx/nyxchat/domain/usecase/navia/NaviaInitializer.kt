package com.nyx.nyxchat.domain.usecase.navia

import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the initialization and lifecycle of Navia DIDComm functionality.
 *
 * Talks to Navia only through [NaviaRepository]; DIDComm operations themselves run in the
 * data-layer repositories, which inject [NaviaRepository] directly.
 *
 * This class is responsible for:
 * - Initializing Navia when the user is authenticated
 * - Cleaning up Navia resources on logout
 * - Providing initialization state to the UI
 *
 * This ensures Navia is only available when the user has completed setup and has a valid session.
 */
@Singleton
class NaviaInitializer
@Inject
constructor(
    private val naviaRepository: NaviaRepository,
) {
    companion object {
        private const val TAG = "NaviaInitializer"
    }

    /**
     * Represents the current state of Navia initialization
     */
    sealed class NaviaState {
        object Uninitialized : NaviaState()

        object Initializing : NaviaState()

        object Initialized : NaviaState()

        data class Error(val message: String) : NaviaState()
    }

    private val _naviaState = MutableStateFlow<NaviaState>(NaviaState.Uninitialized)
    val naviaState: StateFlow<NaviaState> = _naviaState.asStateFlow()

    /**
     * Indicates whether Navia is ready for use
     */
    val isNaviaReady: Boolean
        get() = _naviaState.value is NaviaState.Initialized

    /**
     * Initializes Navia for authenticated users.
     *
     * This should be called when:
     * - User completes PIN setup
     * - User successfully logs in with PIN/biometrics
     *
     * @return true if initialization was successful, false otherwise
     * @throws CancellationException when the calling scope is cancelled mid-initialization; the
     *   state is reset to [NaviaState.Uninitialized] before it propagates
     */
    suspend fun initializeForAuthenticatedUser(): Boolean {
        Logger.d(TAG, "Initializing Navia for authenticated user")

        // Don't re-initialize if already initialized
        if (_naviaState.value is NaviaState.Initialized) {
            Logger.d(TAG, "Navia already initialized")
            return true
        }

        _naviaState.value = NaviaState.Initializing

        return try {
            naviaRepository.initialize()

            _naviaState.value = NaviaState.Initialized
            Logger.d(TAG, "✅ Navia initialized successfully for authenticated user")
            true
        } catch (e: CancellationException) {
            // A cancelled attempt is not a failure: leave no Error behind and step out of
            // Initializing so the next initialize call starts clean.
            _naviaState.value = NaviaState.Uninitialized
            throw e
        } catch (e: UnsatisfiedLinkError) {
            val errorMessage = "Native library loading failed. Please check JNA configuration."
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "❌ Native library loading failed: ${e.javaClass.simpleName}. Please check JNA configuration.")
            _naviaState.value = NaviaState.Error(errorMessage)
            false
        } catch (e: Exception) {
            // Logged by type only, never with e.message or the throwable: the message of a Navia
            // failure can carry DIDs or paths.
            Logger.e(TAG, "❌ Failed to initialize Navia: ${e.javaClass.simpleName}")
            _naviaState.value = NaviaState.Error("Failed to initialize Navia: ${e.message}")
            false
        }
    }

    /**
     * Cleans up Navia resources when the user logs out.
     *
     * This ensures Navia is not accessible when the user is not authenticated.
     *
     * Closes Navia whatever [naviaState] says. Navia can be open while the state is
     * [NaviaState.Error] (the mediator dial opened it lazily after a failed initialise) or
     * [NaviaState.Initializing], and a lock must close it either way. Closing is idempotent: it
     * destroys whatever instance is open and resets, so a Navia that was never opened costs nothing.
     *
     * This does not stop an initialise that is still pending; the caller has to cancel it first,
     * as AuthenticationStateManager does with the one a login launched. An initialise that is not
     * cancelled leaves two residuals:
     * - If it holds NaviaManager's lock when the close arrives, the close waits and destroys what
     *   it opened, but the initialise can then set [NaviaState.Initialized] after this reset,
     *   although Navia is closed. The next login finds "already initialized", and the dial opens
     *   Navia lazily.
     * - If the close takes NaviaManager's lock before the initialise asks for it, the initialise
     *   opens Navia after the close and sets [NaviaState.Initialized], so Navia is open behind
     *   the lock, not only mislabelled.
     */
    suspend fun cleanupOnLogout() {
        Logger.d(TAG, "Cleaning up Navia on logout")

        try {
            naviaRepository.close()
            Logger.d(TAG, "✅ Navia cleaned up successfully")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.e(TAG, "❌ Error cleaning up Navia: ${e.javaClass.simpleName}")
        } finally {
            _naviaState.value = NaviaState.Uninitialized
        }
    }

    /**
     * Attempts to reinitialize Navia after an error.
     *
     * This can be called from the UI to retry initialization if it failed.
     */
    suspend fun retryInitialization(): Boolean {
        if (_naviaState.value is NaviaState.Error) {
            return initializeForAuthenticatedUser()
        }
        return false
    }
}
