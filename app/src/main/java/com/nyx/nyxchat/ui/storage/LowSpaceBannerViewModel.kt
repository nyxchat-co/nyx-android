package com.nyx.nyxchat.ui.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.storage.usecase.DismissLowSpaceBannerUseCase
import com.nyx.nyxchat.domain.storage.usecase.GetLowSpaceBannerUseCase
import com.nyx.nyxchat.domain.storage.usecase.LowSpaceBanner
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** The "Phone is almost full" banner at the top of the chat list. */
@HiltViewModel
class LowSpaceBannerViewModel @Inject constructor(
    private val getBanner: GetLowSpaceBannerUseCase,
    private val dismissBanner: DismissLowSpaceBannerUseCase,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val _banner = MutableStateFlow<LowSpaceBanner?>(null)
    val banner: StateFlow<LowSpaceBanner?> = _banner.asStateFlow()

    private var refreshJob: Job? = null

    /** Looks at the free space again; the list calls it each time it is on screen. */
    fun refresh() {
        // The file system is read here, off the main thread
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch(ioDispatcher) {
            try {
                val banner = getBanner()
                publish(banner)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Free space not read: ${e.javaClass.simpleName}")
                publish(null)
            }
        }
    }

    /** On Main, where a dismissal runs too, so one that came while the space was being read wins. */
    private suspend fun publish(banner: LowSpaceBanner?) = withContext(Dispatchers.Main.immediate) {
        ensureActive()
        _banner.value = banner
    }

    /** Hides the banner for 7 days. */
    fun onDismissed() {
        refreshJob?.cancel()
        dismissBanner()
        _banner.value = null
    }

    private companion object {
        const val TAG = "LowSpaceBannerVM"
    }
}
