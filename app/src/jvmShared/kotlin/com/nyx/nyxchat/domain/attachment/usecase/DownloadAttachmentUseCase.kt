package com.nyx.nyxchat.domain.attachment.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.attachment.repository.AttachmentTransferRepository
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.websocket.usecase.RequireConnectionUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameters for downloading a received attachment.
 *
 * @property attachmentId the local id of the item the user tapped, never its blob id
 */
data class DownloadAttachmentParams(
    val attachmentId: String,
)

/**
 * Downloads a received item the user tapped (`docs/protocols/attachments.md`, "On the device" "Transfers the user
 * started"): the item goes to the transfer layer's download job, which runs under the fixed
 * "Downloading attachment" notification and goes on when the user leaves the app, until the lock.
 * Called while the app is visible, which the job needs to be scheduled.
 *
 * A tap is how an item the automatic downloads leave alone arrives: a video or a file, an
 * image in a whistle thread, an item past its sender's daily cap. A tap on an item already
 * downloading hands it to the job as well, so it goes on in the background.
 *
 * A download needs the mediator for its grant: with no authenticated socket it throws
 * [RequireConnectionUseCase.needsConnection] before anything is handed over, so the tile does not
 * spin on a transfer that cannot start. What is on the phone opens without this use case.
 *
 * A download the transfer layer took also asks for the notification permission's first-transfer
 * request (`docs/protocols/push.md`, "Registration"), as a send does; it never stops the download.
 */
@Singleton
class DownloadAttachmentUseCase @Inject constructor(
    private val transfers: AttachmentTransferRepository,
    private val requestNotificationPermission: RequestNotificationPermissionUseCase,
    private val requireConnection: RequireConnectionUseCase,
) : UseCase<DownloadAttachmentParams, Boolean> {

    private companion object {
        const val TAG = "DownloadAttachment"
    }

    /**
     * @throws com.nyx.nyxchat.domain.model.AppError.ActionFailed when there is no connection to the mediator
     * @return whether the item was handed over; false, with nothing changed, when it is not one that
     *   can be downloaded: already `AVAILABLE`, `EXPIRED`, `CORRUPT` or `REFUSED`, not a received
     *   item, or gone
     */
    override suspend operator fun invoke(params: DownloadAttachmentParams): Boolean {
        if (!requireConnection()) throw requireConnection.failure()
        if (!transfers.download(params.attachmentId)) return false
        requestFirstTransferPermission()
        return true
    }

    /** The shared flow's first-transfer request; it never stops the download (`docs/protocols/attachments.md`, "On the device"). */
    private suspend fun requestFirstTransferPermission() {
        try {
            requestNotificationPermission(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_TRANSFER))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable passed to Logger skips its sanitiser.
            Logger.w(TAG, "Notification permission not requested: ${e.javaClass.simpleName}")
        }
    }
}
