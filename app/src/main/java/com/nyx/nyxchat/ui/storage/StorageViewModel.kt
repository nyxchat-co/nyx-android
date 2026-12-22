package com.nyx.nyxchat.ui.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.domain.storage.StorageUsage
import com.nyx.nyxchat.domain.storage.usecase.DeleteOldMediaUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetAutoDeletePeriodUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetStorageUsageUseCase
import com.nyx.nyxchat.domain.storage.usecase.RunAutoDeleteUseCase
import com.nyx.nyxchat.domain.storage.usecase.SetAutoDeletePeriodUseCase
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** What a finished action tells the user. */
sealed interface StorageNotice {
    data class MediaRemoved(val bytes: Long) : StorageNotice

    data object NothingToRemove : StorageNotice

    data object ChatCleared : StorageNotice

    data object Failed : StorageNotice
}

data class StorageUiState(
    val isLoading: Boolean = true,
    val usage: StorageUsage? = null,
    val autoDelete: AutoDeletePeriod = AutoDeletePeriod.OFF,
    /** The age the user picked and has not confirmed yet. */
    val pendingMediaAge: MediaAge? = null,
    /** A shorter auto-delete period the user picked and has not confirmed yet. */
    val pendingAutoDelete: AutoDeletePeriod? = null,
    val isWorking: Boolean = false,
    val notice: StorageNotice? = null,
)

/** Settings → Storage: the usage and the two phone-wide actions. */
@HiltViewModel
class StorageViewModel @Inject constructor(
    private val getUsage: GetStorageUsageUseCase,
    private val deleteOldMedia: DeleteOldMediaUseCase,
    private val getAutoDelete: GetAutoDeletePeriodUseCase,
    private val setAutoDelete: SetAutoDeletePeriodUseCase,
    private val runAutoDelete: RunAutoDeleteUseCase,
) : ViewModel() {
    private val _uiState = MutableStateFlow(StorageUiState(autoDelete = getAutoDelete()))
    val uiState: StateFlow<StorageUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    /** Reads the usage again; also called when the screen comes back from a chat's detail. */
    fun refresh() {
        viewModelScope.launch {
            try {
                val usage = getUsage()
                _uiState.update { it.copy(isLoading = false, usage = usage) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Usage not read: ${e.javaClass.simpleName}")
                _uiState.update { it.copy(isLoading = false, notice = StorageNotice.Failed) }
            }
        }
    }

    fun onDeleteMediaAgeChosen(age: MediaAge) {
        _uiState.update { it.copy(pendingMediaAge = age) }
    }

    fun onDeleteMediaDismissed() {
        _uiState.update { it.copy(pendingMediaAge = null) }
    }

    fun onDeleteMediaConfirmed() {
        val age = _uiState.value.pendingMediaAge ?: return
        if (_uiState.value.isWorking) {
            _uiState.update { it.copy(pendingMediaAge = null) }
            return
        }
        _uiState.update { it.copy(pendingMediaAge = null, isWorking = true, notice = null) }
        viewModelScope.launch {
            val notice = try {
                val removal = deleteOldMedia(age)
                if (removal.items == 0) StorageNotice.NothingToRemove else StorageNotice.MediaRemoved(removal.bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Media not removed: ${e.javaClass.simpleName}")
                StorageNotice.Failed
            }
            _uiState.update { it.copy(isWorking = false, notice = notice) }
            refresh()
        }
    }

    /** A longer period, or Off, is saved at once; a shorter one deletes what it now covers, so it asks first. */
    fun onAutoDeleteChosen(period: AutoDeletePeriod) {
        if (period.deletesMoreThan(_uiState.value.autoDelete)) {
            _uiState.update { it.copy(pendingAutoDelete = period) }
        } else {
            setAutoDelete(period)
            _uiState.update { it.copy(autoDelete = period) }
        }
    }

    fun onAutoDeleteDismissed() {
        _uiState.update { it.copy(pendingAutoDelete = null) }
    }

    /** Saves the period and runs one pass now; the daily job keeps its schedule. */
    fun onAutoDeleteConfirmed() {
        val period = _uiState.value.pendingAutoDelete ?: return
        if (_uiState.value.isWorking) {
            _uiState.update { it.copy(pendingAutoDelete = null) }
            return
        }
        setAutoDelete(period)
        _uiState.update { it.copy(autoDelete = period, pendingAutoDelete = null, isWorking = true, notice = null) }
        viewModelScope.launch {
            val notice = try {
                runAutoDelete()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Auto-delete not run: ${e.javaClass.simpleName}")
                StorageNotice.Failed
            }
            _uiState.update { it.copy(isWorking = false, notice = notice) }
            refresh()
        }
    }

    fun onNoticeShown() {
        _uiState.update { it.copy(notice = null) }
    }

    private companion object {
        const val TAG = "StorageVM"
    }
}
