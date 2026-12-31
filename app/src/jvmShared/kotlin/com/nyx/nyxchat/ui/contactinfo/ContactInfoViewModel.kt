package com.nyx.nyxchat.ui.contactinfo

import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.usecase.ClearContactVerificationUseCase
import com.nyx.nyxchat.domain.control.usecase.ConfirmDigitsMatchUseCase
import com.nyx.nyxchat.domain.control.usecase.GetContactSecurityUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactNicknameUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactPictureUseCase
import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetShareAvatarUseCase
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.utils.logging.Logger
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the contact sheet of a direct chat shows: the picture and the name the contact is shown with, both the user's to change,
 * the verified mark and, once the user opens Advanced, the security code and the verification link.
 *
 * @property security null until it is read, and for a chat that has none (not a direct, active one)
 * @property advancedOpen the Advanced section is expanded; it starts closed, so the code is never
 *   in front of someone who did not ask for it
 * @property nicknameDraft what the user typed in the name field and has not saved; null while the field shows what is stored
 * @property pictureFailed the last change of the picture did not happen, as for a photo that cannot be read
 */
data class ContactInfoUiState(
    val security: ContactSecurity? = null,
    val advancedOpen: Boolean = false,
    /** A control was tapped and its write is running: a second tap waits for it. */
    val isWriting: Boolean = false,
    val nicknameDraft: String? = null,
    /** A photo that was picked is being made into the contact's picture. */
    val isMakingPicture: Boolean = false,
    val pictureFailed: Boolean = false,
    /** We have a profile picture, so the switch that hides it from this contact has something to switch. */
    val hasOwnPicture: Boolean = false,
    /** This device may record that the codes match, or clear it; a device that holds no root key only shows the mark. */
    val canVerify: Boolean = true,
    /** This device draws photos, so the user can give the contact one. */
    val canChangePicture: Boolean = true,
)

/**
 * The view model of the contact sheet of the direct chat [conversationId]. It reads the security of
 * the chat on creation, each time the sheet opens ([onOpened]) and after the user confirms that
 * the digits match. It lives as long as the chat's back stack entry, not as long as the sheet, so a
 * chat verified in between, by a link or a `contact-confirm`, shows when the sheet opens again.
 */
@HiltViewModel(assistedFactory = ContactInfoViewModel.Factory::class)
class ContactInfoViewModel @AssistedInject constructor(
    @Assisted private val conversationId: String,
    private val getContactSecurity: GetContactSecurityUseCase,
    private val confirmDigitsMatch: ConfirmDigitsMatchUseCase,
    private val clearContactVerification: ClearContactVerificationUseCase,
    private val setContactNickname: SetContactNicknameUseCase,
    private val setShareAvatar: SetShareAvatarUseCase,
    private val setContactPicture: SetContactPictureUseCase,
    private val pictures: ProfilePictureRepository,
    capabilities: PlatformCapabilities,
) : BaseViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(conversationId: String): ContactInfoViewModel
    }

    private val _uiState = MutableStateFlow(ContactInfoUiState(canVerify = capabilities.canVerifyContacts, canChangePicture = capabilities.canDrawPhotos))
    val uiState: StateFlow<ContactInfoUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    /** The sheet was opened: the chat may have been verified since the last time, and Advanced starts closed. */
    fun onOpened() {
        _uiState.update { it.copy(advancedOpen = false, pictureFailed = false) }
        refresh()
    }

    /** Opens or closes the Advanced section. */
    fun onAdvancedToggled() {
        _uiState.value = _uiState.value.copy(advancedOpen = !_uiState.value.advancedOpen)
    }

    /** The user compared the digits with the contact's and they match. */
    fun onDigitsMatch() {
        if (!_uiState.value.canVerify || _uiState.value.security?.verified != false) return
        write("The match could not be recorded") { confirmDigitsMatch(conversationId) }
    }

    /** The user cleared the verification of the chat. Nothing asks first, and Advanced stays open. */
    fun onClearVerificationClicked() {
        if (!_uiState.value.canVerify || _uiState.value.security?.verified != true) return
        write("The verification could not be cleared") { clearContactVerification(conversationId) }
    }

    fun onNicknameDraftChanged(draft: String) {
        _uiState.update { it.copy(nicknameDraft = draft.take(AppConstants.Validation.MAX_NICKNAME_LENGTH)) }
    }

    /**
     * Done, leaving the name field or closing the sheet: what was typed is saved. A blank name, or the one the contact chose
     * themselves, stores no nickname.
     */
    fun onNicknameSaved() {
        val security = _uiState.value.security ?: return
        val typed = _uiState.value.nicknameDraft?.trim() ?: return
        // Their name may be longer than the field takes: cut as the field cuts it, it is still their name
        val theirs = security.theirName.take(AppConstants.Validation.MAX_NICKNAME_LENGTH).trim()
        storeNickname(security, typed.takeIf { it.isNotEmpty() && it != theirs })
    }

    /** The user went back to the name the contact chose. */
    fun onNicknameCleared() {
        storeNickname(_uiState.value.security ?: return, null)
    }

    // Shown at once, so that a second save of the same text, as Done and then leaving the field, writes nothing
    private fun storeNickname(security: ContactSecurity, nickname: String?) {
        _uiState.update { it.copy(nicknameDraft = null, security = security.copy(nickname = nickname, contactName = nickname ?: security.theirName)) }
        if (nickname == security.nickname) return
        viewModelScope.launch {
            try {
                setContactNickname(conversationId, nickname.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The nickname could not be saved: ${e.javaClass.simpleName}")
            }
            // After a write that failed the sheet shows what is stored again
            refresh().join()
        }
    }

    /** The photo picker answered; [uri] is null when the user backed out of it. */
    fun onPicturePicked(uri: String?) {
        if (uri != null) changePicture(uri)
    }

    fun onPictureRemoved() {
        changePicture(null)
    }

    private fun changePicture(uri: String?) {
        if (_uiState.value.isWriting) return
        _uiState.update { it.copy(isMakingPicture = uri != null, pictureFailed = false) }
        write("The picture could not be saved", onFailure = { _uiState.update { it.copy(pictureFailed = true) } }) {
            if (setContactPicture(conversationId, uri) == SetContactPictureUseCase.Result.UNREADABLE) {
                _uiState.update { it.copy(pictureFailed = true) }
            }
        }
    }

    /** The user turned our picture on or off for this contact. */
    fun onShowMyPictureChanged(show: Boolean) {
        write("The picture setting could not be saved") { setShareAvatar(conversationId, show) }
    }

    private fun write(failure: String, onFailure: () -> Unit = {}, action: suspend () -> Unit) {
        if (_uiState.value.isWriting) return
        _uiState.update { it.copy(isWriting = true) }
        viewModelScope.launch {
            try {
                action()
                refresh().join()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only, as in refresh; the sheet keeps showing the chat as it was
                Logger.w(TAG, "$failure: ${e.javaClass.simpleName}")
                onFailure()
            } finally {
                _uiState.update { it.copy(isWriting = false, isMakingPicture = false) }
            }
        }
    }

    private fun refresh() = viewModelScope.launch {
        try {
            val security = getContactSecurity(conversationId)
            val hasOwnPicture = pictures.observeOwn().first() != null
            // Onto the state as it is now: the user types and taps while this reads
            _uiState.update { it.copy(security = security, hasOwnPicture = hasOwnPicture) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The type only: a throwable handed to Logger reaches logcat unsanitised in debug builds
            Logger.w(TAG, "The contact's security could not be read: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "CONTACT_INFO"
    }
}

/** Whether this chat has a contact sheet: a live one-to-one chat with a person. */
fun Conversation.hasContactInfo(): Boolean = type == ConversationType.DIRECT && status == ConversationStatus.ACTIVE
