package com.nyx.nyxchat.ui.chat.schedule

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.message.schedule.CancelScheduledMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.EditScheduledMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.RescheduleMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.ScheduleMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.ScheduledChange
import com.nyx.nyxchat.domain.message.schedule.SendScheduledNowUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The sheet of the scheduled send that is open on the chat screen. */
sealed interface ScheduleSheet {
    /** The time of the draft in the composer, from a long press on Send. */
    data object Draft : ScheduleSheet

    /** The menu of a scheduled message: edit text, change time, send now, delete. */
    data class Menu(val messageId: String) : ScheduleSheet

    /** The text of a scheduled message. */
    data class EditText(val messageId: String) : ScheduleSheet

    /** The time of a scheduled message. */
    data class ChangeTime(val messageId: String) : ScheduleSheet
}

/**
 * What the chat screen does with scheduled messages apart from scheduling the draft, which
 * the composer's own ViewModel does since the draft is its state: which sheet is open, and the
 * four things the menu of a scheduled message offers. Each is the use case's, and a message
 * that was sent or deleted since the menu opened says so through [notices] instead of failing.
 */
@HiltViewModel
class ScheduledSendViewModel @Inject constructor(
    private val rescheduleUseCase: RescheduleMessageUseCase,
    private val editTextUseCase: EditScheduledMessageUseCase,
    private val sendNowUseCase: SendScheduledNowUseCase,
    private val cancelUseCase: CancelScheduledMessageUseCase,
) : ViewModel() {

    private val _sheet = MutableStateFlow<ScheduleSheet?>(null)

    /** The open sheet, or null while none is. */
    val sheet: StateFlow<ScheduleSheet?> = _sheet.asStateFlow()

    /** One-shot refusals, as string resources; no replay, so one raised while away is dropped. */
    private val _notices = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<Int> = _notices.asSharedFlow()

    fun openDraftSheet() {
        _sheet.value = ScheduleSheet.Draft
    }

    fun openMenu(messageId: String) {
        _sheet.value = ScheduleSheet.Menu(messageId)
    }

    fun openEditText(messageId: String) {
        _sheet.value = ScheduleSheet.EditText(messageId)
    }

    fun openChangeTime(messageId: String) {
        _sheet.value = ScheduleSheet.ChangeTime(messageId)
    }

    fun dismiss() {
        _sheet.value = null
    }

    /** Moves [messageId] to [at]. */
    fun changeTime(messageId: String, at: Long) = act { rescheduleUseCase(messageId, at) }

    /** Replaces the text of [messageId]; [hasAttachments] lets a caption be empty, and [viewOnce] lets it be none. */
    fun saveText(messageId: String, text: String, hasAttachments: Boolean, viewOnce: Boolean = false) = act { editTextUseCase(messageId, text, hasAttachments, viewOnce) }

    /** Sends [messageId] now. */
    fun sendNow(messageId: String) = act { sendNowUseCase(messageId) }

    /** Deletes [messageId]. */
    fun delete(messageId: String) = act { cancelUseCase(messageId) }

    private fun act(change: suspend () -> ScheduledChange) {
        _sheet.value = null
        viewModelScope.launch {
            try {
                if (change() == ScheduledChange.GONE) _notices.tryEmit(R.string.schedule_error_gone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The kind only: what failed is a rule, never the user's text
                Logger.w(TAG, "Scheduled message not changed: ${e.javaClass.simpleName}")
                _notices.tryEmit(
                    if ((e as? AppError.ValidationError)?.field == ScheduleMessageUseCase.FIELD_TIME) R.string.schedule_past_time else R.string.schedule_error_not_scheduled,
                )
            }
        }
    }

    private companion object {
        const val TAG = "ScheduledSend"
    }
}
