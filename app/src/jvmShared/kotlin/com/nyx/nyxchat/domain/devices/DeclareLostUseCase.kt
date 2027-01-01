package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import javax.inject.Inject

/**
 * The person says, after a removal, that the removed device was lost or stolen: what the removal left held or waiting goes now, as
 * if they had said so then ([UnlinkDeviceUseCase]). None of the removed devices is listed any more, so it is said of them all.
 */
class DeclareLostUseCase @Inject constructor(
    private val devices: DeviceBook,
    private val removals: RemovalState,
    private val closes: OwedCloses,
    @ApplicationScope private val scope: CoroutineScope,
    private val control: dagger.Lazy<ControlOutboxRepository>,
) {

    // In the app's scope: what was confirmed is finished when the screen that asked is left
    suspend operator fun invoke() = scope.async {
        if (!devices.isMain()) return@async
        removals.tellNow()
        closes.hurry()
        closes.run(null)
        control.get().flush()
    }.await()
}
