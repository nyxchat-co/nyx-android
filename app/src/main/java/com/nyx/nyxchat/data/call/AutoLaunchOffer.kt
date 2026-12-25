package com.nyx.nyxchat.data.call

import android.content.Context
import com.nyx.nyxchat.domain.call.AutoLaunchPrompt
import com.nyx.nyxchat.domain.push.repository.BackgroundDeliverySettingRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one-time sheet that tells a ColorOS phone's owner to turn on "Auto launch" for Nyx, because the system stops a
 * swiped-away app and a call push then finds nothing to start. No app can read that switch, so the sheet comes once per
 * install, only where a call can reach the closed app by push: not at the Maximum level, and not without a push. [shown]
 * records that it was put up, in the no-backup directory, beside the lock-screen offer's own record.
 */
@Singleton
class AutoLaunchOffer internal constructor(
    private val isColorOs: () -> Boolean,
    private val deliveryPossible: suspend () -> Boolean,
    private val privacyLevel: StateFlow<PrivacyLevel>,
    private val inCall: StateFlow<Boolean>,
    private val marker: File,
) : AutoLaunchPrompt {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        engagement: CallEngagement,
        delivery: BackgroundDeliverySettingRepository,
        routes: MediatorRouteRepository,
    ) : this(
        isColorOs = { onColorOs() },
        deliveryPossible = delivery::isDeliveryPossible,
        privacyLevel = routes.privacyLevel,
        inCall = engagement.isCallEngaged,
        marker = File(File(context.noBackupFilesDir, "calls"), "auto_launch_offered"),
    )

    private val open = MutableStateFlow(!marker.exists())
    private val _shownInProcess = MutableStateFlow(false)
    override val shownInProcess: StateFlow<Boolean> = _shownInProcess

    override val visible: Flow<Boolean> = combine(open, inCall, privacyLevel) { open, inCall, level ->
        open && !inCall && level != PrivacyLevel.MAXIMUM && isColorOs()
    }.map { it && deliveryPossible() }

    override fun shown() {
        _shownInProcess.value = true
        marker.parentFile?.mkdirs()
        marker.createNewFile()
    }

    override fun dismiss() {
        open.value = false
    }
}
