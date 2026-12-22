package com.nyx.nyxchat.ui.inapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.utils.rememberPlatformContext
import com.nyx.nyxchat.utils.resourceEntryName
import kotlinx.coroutines.flow.Flow

/**
 * Shows each string resource a ViewModel emits as a notice, for the screens whose ViewModels tell
 * the user about an outcome by id. RESUMED only: a message that lands while the user is in
 * another app is dropped rather than shown late and out of context.
 */
@Composable
fun TransientNotices(messages: Flow<Int>) {
    val notifier = LocalInAppNotifier.current
    val context = rememberPlatformContext()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(messages, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            messages.collect { res ->
                notifier.show(NyxNotice(noticeToneOf(resourceEntryName(context, res)), NoticeText(res)))
            }
        }
    }
}

/**
 * The tone of a message known only by its string name: a failure reads as an error, a finished
 * action as a success and anything else as plain information.
 */
internal fun noticeToneOf(entryName: String): NoticeTone = when {
    ERROR_NAME.containsMatchIn(entryName) -> NoticeTone.Error
    SUCCESS_NAME.containsMatchIn(entryName) -> NoticeTone.Success
    else -> NoticeTone.Info
}

private val ERROR_NAME = Regex("error|failed|unopenable|no_app|not_available|cannot|invalid|not_accepted|too_")
private val SUCCESS_NAME = Regex("copied|saved|_done|toast|sent|accepted|active|cleared|verified")
