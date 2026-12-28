package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nyx.nyxchat.R
import com.nyx.nyxchat.utils.rememberPlatformContext

/** Raises the system's prompt for the phone's own PIN or pattern while [due], and hands its answer to [login]. */
@Composable
internal fun PhoneUnlockEffect(due: Boolean, login: LogInViewModel) {
    val context = rememberPlatformContext()
    LaunchedEffect(due) {
        if (due) showPhoneUnlockPrompt(context, context.getString(R.string.login_unlock_phone_first), login::onPhoneUnlockAnswered)
    }
}
