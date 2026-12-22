package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.ui.gcall.GroupCallJoins
import com.nyx.nyxchat.utils.PlatformContext
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

fun openAppSettings(context: PlatformContext): Boolean = false

fun openBatterySettings(context: PlatformContext): Boolean = false

val systemConfirmsCopy: Boolean get() = false

fun openExactAlarmSettings(context: PlatformContext): Boolean = false

fun showGroupCall(context: PlatformContext, joining: String? = null) {
    if (joining != null) GroupCallJoins.request(joining, fromRing = false)
}

fun shareText(context: PlatformContext, text: String) {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
}

fun isBackgroundRestricted(context: PlatformContext): Boolean = false

fun areNotificationsEnabled(context: PlatformContext): Boolean = true

@Composable
fun rememberIsChangingConfigurations(): () -> Boolean = { false }

fun showCall(context: PlatformContext) = Unit

@Composable
fun rememberScreenReaderOn(): Boolean = false
