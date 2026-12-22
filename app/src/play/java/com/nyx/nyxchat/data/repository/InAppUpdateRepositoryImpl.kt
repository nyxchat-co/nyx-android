package com.nyx.nyxchat.data.repository

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.android.play.core.ktx.requestAppUpdateInfo
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** How long a question to Play may take before the app goes on without its answer. */
internal const val PLAY_ASK_TIMEOUT_MS = 10_000L

/**
 * [InAppUpdateRepository] over Play Core's [AppUpdateManager].
 *
 * The manager is a [dagger.Lazy]: nothing here is built, and Google is not asked, before the
 * mediator has refused the build.
 */
@Singleton
class InAppUpdateRepositoryImpl @Inject constructor(
    private val appUpdateManager: dagger.Lazy<AppUpdateManager>,
) : InAppUpdateRepository {

    override suspend fun startImmediateUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = try {
        val manager = appUpdateManager.get()
        // A Play that never answers must not leave the stage waiting: the store link shows
        val info = withTimeoutOrNull(PLAY_ASK_TIMEOUT_MS) { manager.requestAppUpdateInfo() }
        if (info == null) {
            Logger.w(TAG, "Play did not answer in time")
            false
        } else {
            val inProgress = info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
            val offered = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
            if (inProgress || offered) {
                manager.startUpdateFlowForResult(
                    info,
                    launcher,
                    AppUpdateOptions.newBuilder(AppUpdateType.IMMEDIATE).build(),
                )
            } else {
                Logger.d(TAG, "Play offers no immediate update")
                false
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A sideloaded build or a phone with no Play fails here (the type only: a throwable skips the Logger sanitiser)
        Logger.w(TAG, "Play could not be asked for an update (${e.javaClass.simpleName})")
        false
    }

    private companion object {
        const val TAG = "InAppUpdate"
    }
}
