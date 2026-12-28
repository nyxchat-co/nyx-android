package com.nyx.nyxchat.ui.login

import com.nyx.nyxchat.utils.PlatformContext

internal fun showPhoneUnlockPrompt(context: PlatformContext, title: String, onAnswer: (unlocked: Boolean) -> Unit): () -> Unit {
    onAnswer(false)
    return {}
}
