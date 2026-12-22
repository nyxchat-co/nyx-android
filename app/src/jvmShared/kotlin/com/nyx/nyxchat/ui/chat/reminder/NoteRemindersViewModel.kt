package com.nyx.nyxchat.ui.chat.reminder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.notification.usecase.RequestNotificationPermissionUseCase
import com.nyx.nyxchat.domain.reminder.Reminder
import com.nyx.nyxchat.domain.reminder.ReminderAlarm
import com.nyx.nyxchat.domain.reminder.ReminderIndex
import com.nyx.nyxchat.domain.reminder.RemoveReminderUseCase
import com.nyx.nyxchat.domain.reminder.SetReminderUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The reminder sheet of the Note to self chat, and what follows a reminder that was set: the
 * notification permission once, and, once, the explainer for exact reminders when the system does
 * not allow them yet. A time that is not ahead is refused by the sheet, and again by the use case.
 *
 * @property messageId the note the sheet is about
 * @property current its reminder, or null while it has none
 */
data class ReminderSheetState(val messageId: String, val current: Reminder?)

@HiltViewModel
class NoteRemindersViewModel @Inject constructor(
    private val setReminder: SetReminderUseCase,
    private val removeReminder: RemoveReminderUseCase,
    private val requestNotificationPermission: RequestNotificationPermissionUseCase,
    private val alarm: ReminderAlarm,
    private val index: ReminderIndex,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {

    private val _sheet = MutableStateFlow<ReminderSheetState?>(null)
    val sheet: StateFlow<ReminderSheetState?> = _sheet.asStateFlow()

    private val _explainingExact = MutableStateFlow(false)
    val explainingExact: StateFlow<Boolean> = _explainingExact.asStateFlow()

    private val _notices = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val notices: SharedFlow<Int> = _notices.asSharedFlow()

    fun open(messageId: String, current: Reminder?) {
        _sheet.value = ReminderSheetState(messageId, current)
    }

    fun dismiss() {
        _sheet.value = null
    }

    fun dismissExplainer() {
        _explainingExact.value = false
    }

    fun set(reminder: Reminder) {
        val messageId = _sheet.value?.messageId ?: return
        dismiss()
        viewModelScope.launch {
            try {
                if (!setReminder(messageId, reminder)) {
                    _notices.tryEmit(R.string.reminder_refused)
                    return@launch
                }
                requestNotificationPermission(RequestNotificationPermissionUseCase.Params(RequestNotificationPermissionUseCase.Trigger.FIRST_REMINDER))
                _explainingExact.value = withContext(io) { !alarm.canScheduleExact() && !index.exactExplained.also { index.exactExplained = true } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: a throwable passed to Logger skips its sanitiser.
                Logger.e(TAG, "Reminder not set: ${e.javaClass.simpleName}")
                _notices.tryEmit(R.string.reminder_refused)
            }
        }
    }

    fun remove(messageId: String) {
        viewModelScope.launch {
            try {
                removeReminder(messageId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "Reminder not removed: ${e.javaClass.simpleName}")
                _notices.tryEmit(R.string.reminder_refused)
            }
        }
    }

    private companion object {
        const val TAG = "NoteReminders"
    }
}
