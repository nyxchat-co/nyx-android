package com.nyx.nyxchat.desktop.window

import com.nyx.nyxchat.data.call.rust.ScreenSourceCatalog
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.ui.attachmentviewer.ViewOnceCapture
import com.nyx.nyxchat.ui.call.ScreenShareHost
import com.nyx.nyxchat.utils.logging.Logger
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Screen sharing on the desktop, around the call window. The sources come from the call library; [prepare] takes Nyx's window off the
 * screen when [ShareExposure] says the system cannot keep it out of a whole-screen capture, and the small stop window of `Main` stays
 * in its place until [stop] or the end of the share brings the window back.
 */
@Singleton
class DesktopScreenShare internal constructor(
    private val catalog: ScreenSourceCatalog,
    private val calls: CallController,
    private val groupCalls: GroupCallController,
    private val windowExcluded: () -> Boolean,
    private val os: String,
    private val run: (List<String>) -> Unit,
    private val scope: CoroutineScope,
) : ScreenShareHost {
    @Inject
    constructor(
        catalog: ScreenSourceCatalog,
        calls: CallController,
        groupCalls: GroupCallController,
        capture: ViewOnceCapture,
    ) : this(
        catalog, calls, groupCalls, { capture.excluded }, System.getProperty("os.name"),
        { command -> ProcessBuilder(command).start() },
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    private val sharing: Flow<Boolean> = combine(calls.state, groupCalls.state) { call, group ->
        call.call?.let { it.screenSharing || it.screenStarting } == true || group.self.sharingScreen
    }.distinctUntilChanged()

    private val hiding = ScreenShareHiding(scope, sharing)
    /** True while the Nyx window is off the screen for a share; `Main` shows the stop window then. */
    val hidden: StateFlow<Boolean> = hiding.hidden

    override fun sources(): ScreenSources = catalog.load()

    override fun openPermissionSettings() {
        val command = ShareExposure.permissionSettingsCommand(os) ?: return
        try {
            run(command)
        } catch (e: IOException) {
            Logger.w(TAG, "The settings page did not open: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun prepare(target: ScreenTarget) {
        if (ShareExposure.hidesWindow(target.isScreen, os, windowExcluded())) hiding.hide()
    }

    /** Ends the share from the stop window. */
    fun stop() {
        scope.launch {
            calls.handle(CallEvent.SetScreenShare(null))
            groupCalls.setScreenShare(null)
        }
        hiding.show()
    }

    private companion object {
        const val TAG = "DesktopScreenShare"
    }
}
