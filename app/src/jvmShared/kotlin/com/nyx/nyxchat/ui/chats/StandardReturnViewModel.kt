package com.nyx.nyxchat.ui.chats

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardReturnUseCase
import com.nyx.nyxchat.domain.tor.usecase.ReturnFromStandardUseCase
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.toroffer.reportingLevelChange
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** The way back to the level left through the offer of Standard. */
@HiltViewModel
class StandardReturnViewModel @Inject constructor(
    private val observeStandardReturn: ObserveStandardReturnUseCase,
    private val returnFromStandard: ReturnFromStandardUseCase,
    private val notifier: InAppNotifier,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    /** The number of the offer of the row, null while there is none. */
    val showing: StateFlow<Int?> = observeStandardReturn()

    private val going = AtomicBoolean(false)

    /** The row is on screen, which is what counts it as shown. */
    fun onDrawn() = observeStandardReturn.drawn()

    /** The change runs in the application scope, so leaving the screen does not cut it short. */
    fun onGoBack() {
        if (!going.compareAndSet(false, true)) return
        appScope.launch {
            try {
                notifier.reportingLevelChange { returnFromStandard() }
            } finally {
                going.set(false)
            }
        }
    }
}
