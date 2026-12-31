package com.nyx.nyxchat.domain.onboarding.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.auth.PinProtector
import com.nyx.nyxchat.domain.devices.JoinMarker
import com.nyx.nyxchat.domain.devices.JoinStage
import com.nyx.nyxchat.domain.onboarding.model.StartDestination
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.security.PresenceCheck
import com.nyx.nyxchat.domain.transfer.AppRestarter
import com.nyx.nyxchat.domain.transfer.DeviceWipe
import com.nyx.nyxchat.domain.transfer.OldInstallProbe
import com.nyx.nyxchat.domain.transfer.WipeMarker
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/**
 * Decides where the app opens: [StartDestination.LOGIN] once onboarding has finished on this
 * device, [StartDestination.WELCOME] otherwise.
 *
 * The key vault, made at PIN setup, is the only key source. A device with no vault that holds a
 * finished setup or old data (database files, or Keystore entries from before the vault) is
 * therefore a fresh install: the use case wipes it ([DeviceWipe]), writes a [WipeMarker] and
 * restarts the app ([AppRestarter]), always, so no cache of the old session lives on. The next
 * start finds the marker: with the old data gone it opens normally, and with the old data still
 * there it does not wipe again but answers [StartDestination.CLEAR_APP_DATA]. A device that has a
 * vault is never wiped.
 *
 * A committed key vault on the device means a finished setup whatever the preferences say: an
 * unreadable or lost setup flag opens LOGIN with [Result.checkFailed] set, never WELCOME, since
 * onboarding there would set up a new PIN over the keys of every message on the device.
 *
 * A join to an account that did not finish ([JoinMarker]) is no finished setup, whatever the flag and the vault say: once a main
 * device made the pair the app opens on LOGIN, since the PIN is chosen and the main device is owed word, and the login goes on to a
 * new code ([Result.joinPending]), unless the database, which opens with the PIN, shows an install whose join is over. A code nobody scanned
 * leaves nothing, and the mark goes.
 *
 * Any other failure falls back to WELCOME with [Result.checkFailed] set and the exception's message, if
 * it had one, in [Result.error]; only cancellation is rethrown. The caller maps the answer to a
 * route.
 */
class GetStartDestinationUseCase
@Inject
constructor(
    private val userRepository: UserRepository,
    private val pinProtector: PinProtector,
    private val oldInstallProbe: OldInstallProbe,
    private val deviceWipe: DeviceWipe,
    private val appRestarter: AppRestarter,
    private val wipeMarker: WipeMarker,
    private val presenceCheck: PresenceCheck,
    private val joinMarker: JoinMarker,
) : NoParamsUseCase<GetStartDestinationUseCase.Result> {
    /**
     * @property destination where to open; [StartDestination.WELCOME] when [checkFailed], except
     *   [StartDestination.LOGIN] on a device whose committed key vault says the setup is finished
     *   although the setup flag is lost.
     * @property error the failure's message for the UI. Null on success, and also on a failure
     *   whose exception carried no message, so [checkFailed] is the failure signal to branch on.
     * @property checkFailed true when initialisation or the setup read threw. [destination] is then
     *   a fallback rather than an answer about this device's setup.
     * @property joinPending true when a login, or a session still open, leads to the join and not to the chats.
     */
    data class Result(
        val destination: StartDestination,
        val error: String? = null,
        val checkFailed: Boolean = false,
        val joinPending: Boolean = false,
    )

    override suspend fun invoke(): Result = try {
        wipeOldInstall() ?: decide()
    } catch (e: CancellationException) {
        // A cancelled caller stops here; only genuine failures take the welcome fallback below
        throw e
    } catch (e: Exception) {
        // Even if initialization fails, we should show welcome screen, unless a committed vault
        // says this device has a finished setup
        Result(
            destination = if (hasCommittedVault()) StartDestination.LOGIN else StartDestination.WELCOME,
            error = e.message,
            checkFailed = true,
        )
    }

    private suspend fun decide(): Result {
        when (joinMarker.stage()) {
            JoinStage.PAIRED, JoinStage.FILED -> if (pinProtector.hasVault()) return Result(destination = StartDestination.LOGIN, joinPending = true)
            JoinStage.CODE, null -> Unit
        }
        joinMarker.clear()
        val isSetupComplete = userRepository.isSetupComplete()

        return if (isSetupComplete) {
            // A setup whose vault commit failed or was cut off by a process death catches up here
            commitQuietly()
            Result(destination = StartDestination.LOGIN)
        } else if (hasCommittedVault()) {
            Result(destination = StartDestination.LOGIN, checkFailed = true)
        } else {
            Result(destination = StartDestination.WELCOME)
        }
    }

    /**
     * Handles a device that has no vault: wipes it when it holds a finished setup or old data and
     * restarts the app (never during a presence erase, which is already on its way to its own restart), or, right after such a wipe, finds the old data still there. Null when the
     * device is to be decided as usual. The restart ends the process, so nothing returns from it on
     * a phone.
     */
    private suspend fun wipeOldInstall(): Result? {
        if (pinProtector.hasVault()) return null
        // A presence erase destroys the vault first: that device is mid-erase, not an old install
        if (presenceCheck.isErasing) return Result(destination = StartDestination.WELCOME)
        val hasOldData = oldInstallProbe.hasOldData()
        val setupComplete = userRepository.isSetupComplete()
        if (wipeMarker.isSet()) {
            if (hasOldData || setupComplete) return Result(destination = StartDestination.CLEAR_APP_DATA)
            wipeMarker.clear()
            return null
        }
        if (!hasOldData && !setupComplete) return null
        Logger.w(TAG, "No key vault but old data: wiping as a fresh install")
        deviceWipe.wipe()
        wipeMarker.set()
        appRestarter.restart()
        return Result(destination = StartDestination.WELCOME)
    }

    private suspend fun hasCommittedVault(): Boolean = try {
        pinProtector.hasCommittedVault()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    private suspend fun commitQuietly() {
        try {
            pinProtector.commit()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The vault stays uncommitted; the next launch tries again
        }
    }

    private companion object {
        const val TAG = "GetStartDestination"
    }
}
