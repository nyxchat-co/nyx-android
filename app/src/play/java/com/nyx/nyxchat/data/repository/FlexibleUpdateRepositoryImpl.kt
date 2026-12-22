package com.nyx.nyxchat.data.repository

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallState
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.ktx.requestAppUpdateInfo
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.model.listedVersionCode
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.UpdateChannelProvider
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [FlexibleUpdateRepository] over Play Core's [AppUpdateManager].
 *
 * The manager is a [dagger.Lazy], as in [InAppUpdateRepositoryImpl]: Google is not asked before
 * the mediator has announced a newer build, and never by itself while Tor carries all chats. Play's install-state events are listened to from the start of the flow until
 * the download is installed, fails or is cancelled.
 */
@Singleton
class FlexibleUpdateRepositoryImpl @Inject constructor(
    private val appUpdateManager: dagger.Lazy<AppUpdateManager>,
    private val channelProvider: UpdateChannelProvider,
    private val mediatorRoute: MediatorRouteRepository,
) : FlexibleUpdateRepository {

    private val _flexibleUpdate = MutableStateFlow<FlexibleUpdate>(FlexibleUpdate.None)
    override val flexibleUpdate: StateFlow<FlexibleUpdate> = _flexibleUpdate.asStateFlow()

    private val installListener = InstallStateUpdatedListener { state -> onInstallState(state) }

    override suspend fun checkFlexibleUpdate(soft: SoftUpdate?) {
        try {
            if (soft == null) {
                _flexibleUpdate.value = FlexibleUpdate.None
                return
            }
            if (channelProvider.channel() != UpdateChannel.Play || mediatorRoute.torForAll.first()) {
                // Play is asked only once the person taps Update
                _flexibleUpdate.value = FlexibleUpdate.Available(soft.versionCode.toInt())
                return
            }
            val manager = appUpdateManager.get()
            val info = requestInfo(manager) ?: return
            val code = info.availableVersionCode()
            val next = when {
                info.installStatus() == InstallStatus.DOWNLOADED -> FlexibleUpdate.Downloaded(code)
                info.installStatus() == InstallStatus.DOWNLOADING || info.installStatus() == InstallStatus.PENDING -> {
                    // A download started before this process: follow it to its end
                    manager.registerListener(installListener)
                    FlexibleUpdate.Downloading(code)
                }
                info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                    info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> FlexibleUpdate.Available(code)
                else -> FlexibleUpdate.None
            }
            _flexibleUpdate.value = next
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A sideloaded build or a phone with no Play fails here (the type only: a throwable skips the Logger sanitiser)
            Logger.w(TAG, "Play could not be asked for an update (${e.javaClass.simpleName})")
        }
    }

    override suspend fun startFlexibleUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = try {
        val manager = appUpdateManager.get()
        val info = requestInfo(manager)
        if (info != null && info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
            manager.registerListener(installListener)
            val started = manager.startUpdateFlowForResult(
                info,
                launcher,
                AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(),
            )
            if (!started) manager.unregisterListener(installListener)
            started
        } else {
            Logger.d(TAG, "Play offers no flexible update")
            false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Play could not start the flexible update (${e.javaClass.simpleName})")
        false
    }

    override suspend fun completeUpdate() {
        try {
            appUpdateManager.get().completeUpdate()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Play could not install the update (${e.javaClass.simpleName})")
        }
    }

    /** Play's answer, or null when it does not come within [PLAY_ASK_TIMEOUT_MS]. */
    private suspend fun requestInfo(manager: AppUpdateManager): AppUpdateInfo? {
        val info = withTimeoutOrNull(PLAY_ASK_TIMEOUT_MS) { manager.requestAppUpdateInfo() }
        if (info == null) Logger.w(TAG, "Play did not answer in time")
        return info
    }

    private fun onInstallState(state: InstallState) {
        val code = _flexibleUpdate.value.listedVersionCode ?: return
        when (state.installStatus()) {
            InstallStatus.PENDING, InstallStatus.DOWNLOADING -> _flexibleUpdate.value = FlexibleUpdate.Downloading(code)
            InstallStatus.DOWNLOADED -> _flexibleUpdate.value = FlexibleUpdate.Downloaded(code)
            // The download did not finish: the offer stands, so the user can start it again
            InstallStatus.FAILED, InstallStatus.CANCELED -> {
                stopListening()
                _flexibleUpdate.value = FlexibleUpdate.Available(code)
            }
            InstallStatus.INSTALLING, InstallStatus.INSTALLED -> {
                stopListening()
                _flexibleUpdate.value = FlexibleUpdate.None
            }
            else -> Unit
        }
    }

    private fun stopListening() {
        try {
            appUpdateManager.get().unregisterListener(installListener)
        } catch (e: Exception) {
            Logger.w(TAG, "The install listener was not removed (${e.javaClass.simpleName})")
        }
    }

    private companion object {
        const val TAG = "FlexibleUpdate"
    }
}
