package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RootAccess
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.qr.QrCodeRenderer
import com.nyx.nyxchat.domain.qr.QrMatrix
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.delay
import javax.inject.Inject

/**
 * Use case to generate invite QR code with automatic retry logic
 * Wraps GenerateInviteQrCodeUseCase with retry capability for network resilience. The link is
 * advertised to the mediator, so with no connection it answers [Result.NeedsConnection] at once
 * instead of spending its retries.
 */
class GenerateInviteQrCodeWithRetryUseCase @Inject constructor(
    private val inviteRepository: InviteRepository,
    private val qrCodeRenderer: QrCodeRenderer,
    private val requireConnection: RequireConnectionUseCase,
    private val roots: RootAccess,
) {
    companion object {
        private const val TAG = "GenerateInviteQrCodeWithRetryUseCase"
        private const val MAX_RETRIES = 3
        private const val INITIAL_RETRY_DELAY_MS = 1000L
        private const val NULL_INVITE_LINK = "NullInviteLink"
        private const val UNKNOWN_ERROR = "UnknownError"
        private const val MAIN_DEVICE_AWAY = "MainDeviceAway"
    }

    sealed class Result {
        data class Success(val qrCode: QrMatrix, val qrData: String) : Result() {
            // Fixed text only: the QR data carries our DID and our name
            override fun toString(): String = "Success"
        }

        /** The socket is not authenticated: nothing was generated, and a retry would wait for the same thing. */
        data object NeedsConnection : Result()

        /** A linked device at Maximum: the code is shown on the main device only. */
        data object MainDeviceOnly : Result()

        /**
         * [errorType] names the last attempt's failure for the log: its type (`NullInviteLink`
         * for a link that came back null), never its text, which can quote DIDs. The UI shows
         * its own localized copy.
         */
        data class Error(val errorType: String, val attemptsUsed: Int) : Result()
    }

    /**
     * Generates invite QR code with retry logic
     * @param contactName Name of the contact for the invitation
     * @param maxRetries Maximum number of retry attempts (default: 3)
     * @return Result containing the QR code and its data, or error with attempt count
     */
    private suspend fun codeFromMainDevice(): kotlin.Result<String> = when (val reply = roots.ask(LinkItems.OP_SHOW_CODE)) {
        is RootRequests.Reply.Done -> reply.result.optString("code").takeIf { it.isNotBlank() }?.let { kotlin.Result.success(it) } ?: kotlin.Result.failure(IllegalStateException(NULL_INVITE_LINK))
        is RootRequests.Reply.Failed -> kotlin.Result.failure(if (reply.error == RootRequests.ERROR_MAIN_ONLY) MainDeviceOnly() else IllegalStateException(MAIN_DEVICE_AWAY))
        else -> kotlin.Result.failure(IllegalStateException(MAIN_DEVICE_AWAY))
    }

    /** The code is the main device's to show ([RootRequests]). */
    private class MainDeviceOnly : IllegalStateException()

    /** Whether the code is the main device's alone to show ([RootAccess.refusedHere]), which needs no connection to say. */
    suspend fun mainDeviceOnly(): Boolean = !roots.isMain() && roots.refusedHere(LinkItems.OP_SHOW_CODE)

    suspend operator fun invoke(
        contactName: String,
        maxRetries: Int = MAX_RETRIES,
    ): Result {
        if (!requireConnection()) return Result.NeedsConnection

        var lastError: String? = null
        var attempt = 0

        repeat(maxRetries) { currentAttempt ->
            attempt = currentAttempt + 1
            // The name stays out: it is who we are, and logs carry no names
            Logger.d(TAG, "Attempt $attempt of $maxRetries to generate QR code")

            // A linked device holds no root key: the main device makes the code, with its own name
            val linkResult = if (roots.isMain()) inviteRepository.generateInviteLink(contactName) else codeFromMainDevice()

            when {
                linkResult.isSuccess -> {
                    val qrData = linkResult.getOrNull()
                    if (qrData != null) {
                        try {
                            val qrMatrix = qrCodeRenderer.render(
                                content = qrData,
                                sizePixels = 1600,
                            )
                            Logger.d(TAG, "Successfully generated QR code on attempt $attempt")
                            return Result.Success(qrMatrix, qrData)
                        } catch (e: Exception) {
                            lastError = e.javaClass.simpleName
                            Logger.e(TAG, "QR generation failed on attempt $attempt: $lastError")
                        }
                    } else {
                        lastError = NULL_INVITE_LINK
                        Logger.e(TAG, "Invite link was null on attempt $attempt")
                    }
                }
                else -> {
                    val failure = linkResult.exceptionOrNull()
                    // No retry would change it
                    if (failure is MainDeviceOnly) return Result.MainDeviceOnly
                    lastError = failure?.javaClass?.simpleName ?: UNKNOWN_ERROR
                    Logger.e(TAG, "Failed to generate invite link on attempt $attempt: $lastError")
                    // The key exchange already made its one retry: a new DID per attempt would only leave more behind
                    if (failure is InviteKeyUnavailableException) return Result.Error(lastError, attempt)
                }
            }

            // Don't delay after the last attempt
            if (attempt < maxRetries) {
                val delayMs = INITIAL_RETRY_DELAY_MS * attempt // Exponential backoff
                Logger.d(TAG, "Retrying in ${delayMs}ms...")
                delay(delayMs)
            }
        }

        Logger.e(TAG, "Failed to generate QR code after $attempt attempts")
        return Result.Error(
            errorType = lastError ?: UNKNOWN_ERROR,
            attemptsUsed = attempt,
        )
    }
}
