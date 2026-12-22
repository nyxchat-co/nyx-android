package com.nyx.nyxchat.ui.update

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.version.model.UpdateChannel
import com.nyx.nyxchat.domain.version.usecase.GetUpdateChannelUseCase
import com.nyx.nyxchat.domain.version.usecase.StartImmediateUpdateUseCase
import com.nyx.nyxchat.domain.websocket.usecase.ObserveUpdateRequiredUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Where the update of a build the mediator refuses (`update_required`) stands.
 *
 * Sending is off for the whole time the mediator refuses the build; reading, receiving and ACKs
 * carry on, and what was written stays queued. The stage only says what the screen shows.
 */
enum class UpdateStage {
    /** The mediator takes this build. */
    IDLE,

    /** The mediator refuses it, and Play has yet to be asked for an immediate update. */
    ASKING_PLAY,

    /** Play's immediate update flow is on screen. */
    PLAY_RUNNING,

    /** Play offers none, or the flow ended without an update: the blocking sheet with the store link shows. */
    SHEET,

    /** The sheet was dismissed: the app is read-only until the mediator takes the build. */
    READ_ONLY,
}

/**
 * Drives the update screens of the signed-in app: Play's IMMEDIATE flow first, then, where Play
 * offers none or the flow does not end in an update, the blocking sheet, which can be dismissed
 * only to a read-only state. The stage goes back to [UpdateStage.IDLE] when the mediator takes the
 * build again (the app was updated, or the mediator lowered `min_client`), so the sheet and the
 * read-only state clear without a restart.
 *
 * Created only past the PIN: asking Play contacts Google.
 */
@HiltViewModel
class UpdateRequiredViewModel @Inject constructor(
    observeUpdateRequiredUseCase: ObserveUpdateRequiredUseCase,
    private val startImmediateUpdateUseCase: StartImmediateUpdateUseCase,
    private val observeTorForAllUseCase: ObserveTorForAllUseCase,
    getUpdateChannelUseCase: GetUpdateChannelUseCase,
) : ViewModel() {

    /** Where this install came from, which decides where its update comes from. */
    val channel: UpdateChannel = getUpdateChannelUseCase()

    private val _stage = MutableStateFlow(UpdateStage.IDLE)
    val stage: StateFlow<UpdateStage> = _stage.asStateFlow()

    init {
        viewModelScope.launch {
            observeUpdateRequiredUseCase().collect { required ->
                if (required == null) {
                    _stage.value = UpdateStage.IDLE
                } else {
                    // A dismissed sheet stays dismissed while the same refusal holds
                    if (_stage.value == UpdateStage.IDLE) {
                        val first = if (mayAskPlayByItself()) UpdateStage.ASKING_PLAY else UpdateStage.SHEET
                        _stage.update { if (it == UpdateStage.IDLE) first else it }
                    }
                }
            }
        }
    }

    /**
     * Whether Play may be asked before the person taps Update: only an install from Play, and not
     * while Tor carries all chats, which keeps the app from contacting Google by itself.
     */
    private suspend fun mayAskPlayByItself(): Boolean = channel == UpdateChannel.Play && !observeTorForAllUseCase().first()

    /**
     * The sheet's or the strip's Update. With Tor for all chats on, an install from Play asks Play
     * now, since the person has tapped; any other case, and a Play that offers none, goes to
     * [openUpdate], the link of the channel.
     */
    fun onUpdateTapped(launcher: ActivityResultLauncher<IntentSenderRequest>, openUpdate: () -> Unit) {
        viewModelScope.launch {
            val askPlay = channel == UpdateChannel.Play && observeTorForAllUseCase().first()
            if (askPlay && startImmediateUpdateUseCase(launcher)) {
                _stage.update { if (it == UpdateStage.SHEET) UpdateStage.PLAY_RUNNING else it }
            } else {
                openUpdate()
            }
        }
    }

    /**
     * Asks Play for the immediate update through [launcher], while the stage is
     * [UpdateStage.ASKING_PLAY]: the flow is on screen ([UpdateStage.PLAY_RUNNING]) or Play offers
     * none ([UpdateStage.SHEET]). The screen calls it only while the activity is resumed, since
     * Play's flow cannot start from the background.
     */
    suspend fun startPlayFlow(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        if (_stage.value != UpdateStage.ASKING_PLAY) return
        val started = startImmediateUpdateUseCase(launcher)
        _stage.update {
            if (it != UpdateStage.ASKING_PLAY) {
                it
            } else if (started) {
                UpdateStage.PLAY_RUNNING
            } else {
                UpdateStage.SHEET
            }
        }
    }

    /**
     * The result of Play's flow. A user who declined, or a flow that failed, lands on the sheet; an
     * accepted update restarts the app, so nothing is left to do for it.
     */
    fun onPlayResult(resultCode: Int) {
        if (resultCode == RESULT_OK) return
        _stage.update { if (it == UpdateStage.PLAY_RUNNING) UpdateStage.SHEET else it }
    }

    /**
     * The app came back to the foreground. Play's flow can be left running behind it (Home pressed
     * during the download), so a flow that was on screen is asked for again: Play resumes the one
     * in progress, or starts afresh, or offers none and the sheet shows.
     */
    fun onResumed() {
        _stage.update { if (it == UpdateStage.PLAY_RUNNING) UpdateStage.ASKING_PLAY else it }
    }

    /** The sheet's way out: the app stays, read-only, until the mediator takes the build. */
    fun onKeepReading() {
        _stage.update { if (it == UpdateStage.SHEET) UpdateStage.READ_ONLY else it }
    }

    private companion object {
        /** `Activity.RESULT_OK`, spelled out so the logic reads on the JVM. */
        const val RESULT_OK = -1
    }
}
