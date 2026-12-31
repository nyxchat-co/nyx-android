package com.nyx.nyxchat.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import com.nyx.nyxchat.desktop.shell.SystemCommands
import com.nyx.nyxchat.desktop.update.DesktopUpdateController
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import com.nyx.nyxchat.ui.paywall.SubscriptionEndedBannerHost
import com.nyx.nyxchat.ui.update.ClockFaultStrip
import com.nyx.nyxchat.ui.update.FlexibleUpdateBanner
import com.nyx.nyxchat.ui.update.UpdateReadOnlyBanner
import com.nyx.nyxchat.ui.update.UpdateRequiredSheet
import com.nyx.nyxchat.ui.update.target
import java.util.Locale

/**
 * The banners above the signed-in app, in the order the phone stacks them. [keepReading] is the answer to the update sheet,
 * which the caller holds: the strips can move within the window, and the sheet does not come back for that.
 */
@Composable
internal fun SignedInBanners(
    observeUpdateRequired: ObserveUpdateRequiredUseCase,
    updates: DesktopUpdateController,
    locale: Locale,
    openDateSettings: (() -> Unit)?,
    keepReading: MutableState<Boolean>,
) {
    ClockFaultStrip(onOpenSettings = openDateSettings)
    UpdateRequiredSurfaces(observeUpdateRequired, locale.language, keepReading)
    SoftUpdateBanner(updates, locale.language)
    SubscriptionEndedBannerHost()
}

/**
 * The update the mediator asks for: a sheet first, which can be dismissed to a read-only strip, and both go when the
 * mediator takes the build again. The update is the download page; the desktop has no store.
 */
@Composable
private fun UpdateRequiredSurfaces(observe: ObserveUpdateRequiredUseCase, language: String, answer: MutableState<Boolean>) {
    val required by observe().collectAsState()
    var keepReading by answer
    LaunchedEffect(required == null) { if (required == null) keepReading = false }
    if (required == null) return
    val openUpdate = rememberOpenDownloadPage(language)
    UpdateRequiredSheet(isVisible = !keepReading, onUpdate = openUpdate, onKeepReading = { keepReading = true })
    if (keepReading) UpdateReadOnlyBanner(onUpdate = openUpdate)
}

/** The newer build the mediator announces while it still takes this one: the phone's banner, and nothing while it refuses the build. */
@Composable
private fun SoftUpdateBanner(updates: DesktopUpdateController, language: String) {
    val banner by updates.banner.collectAsState()
    val urgent by updates.urgent.collectAsState()
    // Nothing installs yet, so the controller offers no restart and the empty onRestart is never offered
    FlexibleUpdateBanner(update = banner, urgent = urgent, onUpdate = rememberOpenDownloadPage(language), onRestart = {}, onDismiss = updates::dismiss)
}

@Composable
private fun rememberOpenDownloadPage(language: String): () -> Unit {
    val uriHandler = LocalUriHandler.current
    return { uriHandler.openUri(UpdateChannel.Sideload.target(language, "").uri) }
}

/** The date and time settings of the system, where it has them. */
internal fun dateSettingsOpener(osName: String): (() -> Unit)? = when {
    osName.startsWith("Mac") -> { { SystemCommands.run("open", "x-apple.systempreferences:com.apple.Date-Time-Settings.extension") } }
    osName.startsWith("Windows") -> { { SystemCommands.run("cmd", "/c", "start", "ms-settings:dateandtime") } }
    else -> null
}
