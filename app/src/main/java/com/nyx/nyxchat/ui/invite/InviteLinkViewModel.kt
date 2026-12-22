package com.nyx.nyxchat.ui.invite

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.invite.PendingInviteStore
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.qrscan.QrScanError
import com.nyx.nyxchat.utils.DisplayNameSanitizer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.json.JSONObject
import javax.inject.Inject

/** An invite link waiting for "Add <name>?": the inviter's name as the code carries it. */
data class LinkConfirm(val name: String) {
    /** The name stays out of any log. */
    override fun toString(): String = "LinkConfirm"
}

/**
 * The confirmation of an invite link opened from outside, for the whole app: it follows
 * [PendingInviteStore] and says "Add <name>?" whichever screen is up. Nothing goes to the mediator
 * until [onConfirmed] hands the exact code that was shown back to the caller, who runs the same
 * flow as a scan of it. The payload and the name are never logged.
 */
@HiltViewModel
class InviteLinkViewModel @Inject constructor(
    private val pendingInvites: PendingInviteStore,
) : BaseViewModel() {

    companion object {
        /** Add is ignored for this long after the confirmation changes, against a tap meant for the last one. */
        const val ADD_DEBOUNCE_MS = 500L
    }

    private val _confirm = MutableStateFlow<LinkConfirm?>(null)

    /** The confirmation to show, or null. */
    val confirm: StateFlow<LinkConfirm?> = _confirm.asStateFlow()

    private val _errors = MutableSharedFlow<QrScanError>(extraBufferCapacity = 1)

    /** What went wrong with a link, for a notice. */
    val errors: SharedFlow<QrScanError> = _errors.asSharedFlow()

    /** The wall clock, for the Add debounce. */
    @VisibleForTesting
    internal var currentTimeMillis: () -> Long = System::currentTimeMillis

    /** The payload behind [confirm], the exact code whose name is on screen. Never in UI state or a log. */
    private var confirmCode: String? = null

    /** When [confirm] last changed or was offered again. */
    private var confirmShownAtMs = 0L

    init {
        viewModelScope.launch {
            // A link waiting covers one that arrived before this screen; every offer covers the same
            // link opened again
            merge(pendingInvites.awaiting.map { }, pendingInvites.offered).collect { show(pendingInvites.waiting()) }
        }
    }

    private fun show(code: String?) {
        if (code == null) {
            confirmCode = null
            _confirm.value = null
            return
        }
        val name = nameOf(code)
        if (name == null) {
            // A link that passed the codec but not this parse: nothing to confirm
            pendingInvites.cancel()
            _errors.tryEmit(QrScanError.LINK_INVALID)
            return
        }
        confirmCode = code
        confirmShownAtMs = currentTimeMillis()
        _confirm.value = LinkConfirm(name)
    }

    private fun nameOf(code: String): String? = try {
        DisplayNameSanitizer.sanitize(JSONObject(code).getString("name")).takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    /**
     * The user tapped Add on the confirmation that showed [shownName]. Returns the code to run the
     * scan flow for, and empties the store; null when the tap is ignored: it was for a name that
     * was swapped for a newer offer, or came within [ADD_DEBOUNCE_MS] of the offer changing. A link
     * that is gone by then is reported through [errors].
     */
    fun onConfirmed(shownName: String): String? {
        val current = _confirm.value ?: return null
        val code = confirmCode ?: return null
        if (current.name != shownName) return null
        if (currentTimeMillis() - confirmShownAtMs < ADD_DEBOUNCE_MS) return null
        confirmCode = null
        _confirm.value = null
        val claimed = pendingInvites.claim(code)
        if (claimed == null) _errors.tryEmit(QrScanError.LINK_INVALID)
        return claimed
    }

    /** The user said no to the link: it is forgotten. */
    fun onDismissed() {
        pendingInvites.cancel()
        confirmCode = null
        _confirm.value = null
    }
}
