package com.nyx.nyxchat.ui.inapp

import androidx.annotation.StringRes
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** What a notice says about the action it follows. Only the icon and the title of an error take the error colour. */
enum class NoticeTone { Success, Info, Error }

/** A string resource and its arguments, resolved by the host because only the composable knows the user's locale. */
data class NoticeText(@StringRes val res: Int, val args: List<Any> = emptyList())

/** A button on the notice, "Undo" or "Retry". */
class NoticeAction(@StringRes val labelRes: Int, val onClick: () -> Unit)

/**
 * One short message for the glass banner. No message content, code or phrase ever goes into [title],
 * [body] or their arguments, and one that names a person is [isPastPinOnly].
 *
 * @property onDismiss set for a notice that stays until the person puts it away, and called when they do.
 * @property isPastPinOnly shows only while the app is unlocked: the banner is above the login screen too.
 */
class NyxNotice(
    val tone: NoticeTone,
    val title: NoticeText,
    val body: NoticeText? = null,
    val action: NoticeAction? = null,
    val isPastPinOnly: Boolean = false,
    val onDismiss: (() -> Unit)? = null,
) {
    /** Two notices that read the same collapse into one on screen. */
    fun readsAs(other: NyxNotice): Boolean = tone == other.tone &&
        title == other.title &&
        body == other.body &&
        action?.labelRes == other.action?.labelRes
}

/**
 * Where the app says that something happened: a copy, a save, a failed action. The host in the
 * root of the app shows what arrives here, so a screen or a ViewModel only calls [show] or one of
 * the shortcuts.
 *
 * An event stream and not state, so a rotation does not announce the same thing twice. A notice
 * raised while no host is listening (the app is not in front, or still starting) waits in a
 * single slot for [EARLY_WINDOW_MS] and is dropped after that rather than surfacing late.
 */
@Singleton
class InAppNotifier @Inject constructor() {
    private val stream = MutableSharedFlow<NyxNotice>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<NyxNotice> = stream.asSharedFlow()

    private val withdrawn = MutableSharedFlow<NyxNotice>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val withdrawals: SharedFlow<NyxNotice> = withdrawn.asSharedFlow()

    private val lasting = MutableStateFlow<NyxNotice?>(null)

    /** A condition that holds rather than an event: shown until [stand] takes it away, under any event in the meantime, and not to be swiped off. */
    val standing: StateFlow<NyxNotice?> = lasting.asStateFlow()

    private var early: Pair<NyxNotice, Long>? = null

    fun stand(notice: NyxNotice?) {
        lasting.value = notice
    }

    fun show(notice: NyxNotice) {
        synchronized(this) {
            early = if (stream.subscriptionCount.value == 0) notice to System.nanoTime() else null
        }
        stream.tryEmit(notice)
    }

    /** Takes [notice] down with the screen it belongs to. */
    fun withdraw(notice: NyxNotice) {
        synchronized(this) { if (early?.first === notice) early = null }
        withdrawn.tryEmit(notice)
    }

    fun show(@StringRes title: Int, tone: NoticeTone) = show(NyxNotice(tone, NoticeText(title)))

    fun success(@StringRes title: Int, vararg args: Any) = show(NyxNotice(NoticeTone.Success, NoticeText(title, args.toList())))

    fun info(@StringRes title: Int, vararg args: Any) = show(NyxNotice(NoticeTone.Info, NoticeText(title, args.toList())))

    fun error(@StringRes title: Int, @StringRes body: Int? = null, action: NoticeAction? = null) = show(NyxNotice(NoticeTone.Error, NoticeText(title), body?.let { NoticeText(it) }, action))

    /** The notice raised while nobody listened, if it is still fresh. The host asks once as it starts listening. */
    fun takeEarly(): NyxNotice? = synchronized(this) {
        val (notice, at) = early ?: return null
        early = null
        notice.takeIf { (System.nanoTime() - at) / NANOS_PER_MS < EARLY_WINDOW_MS }
    }

    internal companion object {
        const val EARLY_WINDOW_MS = 5_000L
        private const val NANOS_PER_MS = 1_000_000L
    }
}

/** The notifier of the app. A screen outside the root host, a preview say, gets a private one that shows nothing. */
val LocalInAppNotifier = staticCompositionLocalOf { InAppNotifier() }
