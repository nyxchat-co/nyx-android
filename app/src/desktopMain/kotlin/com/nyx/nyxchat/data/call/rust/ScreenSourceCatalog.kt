package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.domain.call.ScreenSources
import com.nyx.nyxchat.domain.call.ScreenTarget
import com.nyx.nyxchat.utils.logging.Logger
import uniffi.navia_call.CallException
import uniffi.navia_call.ScreenKind
import uniffi.navia_call.ScreenSource
import uniffi.navia_call.screenSources
import javax.inject.Inject
import javax.inject.Singleton

/** The title of Nyx's own window. */
const val NYX_WINDOW_TITLE = "Nyx"

/**
 * The screens and windows the call library can capture. A window titled like Nyx's own is dropped here as well: the library leaves the app's
 * own process out of what it lists, and a share must never offer the window that holds the call.
 */
@Singleton
class ScreenSourceCatalog internal constructor(private val read: () -> List<ScreenSource>) {
    @Inject
    constructor() : this(::screenSources)

    fun load(): ScreenSources {
        val all = try {
            read()
        } catch (e: CallException.ScreenPermission) {
            return ScreenSources.PermissionDenied
        } catch (e: CallException) {
            Logger.w(TAG, "The screens could not be listed: ${e.javaClass.simpleName}")
            return ScreenSources.Failed
        } catch (e: LinkageError) {
            Logger.w(TAG, "The call library did not load: ${e.javaClass.simpleName}")
            return ScreenSources.Failed
        }
        val offered = all.filter { it.kind == ScreenKind.SCREEN || (it.title.isNotBlank() && it.title != NYX_WINDOW_TITLE) }
        return ScreenSources.Found(
            screens = offered.filter { it.kind == ScreenKind.SCREEN }.map { ScreenTarget(it.id, it.title, isScreen = true) },
            windows = offered.filter { it.kind == ScreenKind.WINDOW }.map { ScreenTarget(it.id, it.title, isScreen = false) },
        )
    }

    private companion object {
        const val TAG = "ScreenSourceCatalog"
    }
}
