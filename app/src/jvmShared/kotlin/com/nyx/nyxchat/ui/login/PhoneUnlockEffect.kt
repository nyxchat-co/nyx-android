package com.nyx.nyxchat.ui.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.nyx.nyxchat.R
import com.nyx.nyxchat.utils.PlatformContext
import com.nyx.nyxchat.utils.rememberPlatformContext

/** Raises the system's prompt for the phone's own PIN or pattern while [due], and hands its answer to [login]. A pad that goes takes both the prompt and the PIN on hold with it. */
@Composable
internal fun PhoneUnlockEffect(
    due: Boolean,
    login: LogInViewModel,
    show: (PlatformContext, String, (Boolean) -> Unit) -> () -> Unit = ::showPhoneUnlockPrompt,
) {
    val context = rememberPlatformContext()
    DisposableEffect(due) {
        val cancel = if (due) show(context, context.getString(R.string.login_unlock_phone_first), login::onPhoneUnlockAnswered) else null
        onDispose {
            if (cancel != null) {
                login.onPhoneUnlockAnswered(unlocked = false)
                cancel()
            }
        }
    }
}
