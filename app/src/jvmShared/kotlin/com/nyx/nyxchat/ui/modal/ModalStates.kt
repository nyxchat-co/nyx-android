package com.nyx.nyxchat.ui.modal

import androidx.annotation.StringRes
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.ui.common.QrBitmap

/**
 * Global state for invite connection modal
 */
data class InviteModalState(
    val isVisible: Boolean = false,
    val contactName: String = "",
    val profileInitials: String = "",
    val isLoading: Boolean = false,
    /** String resource for the current error, or null — resolved in the composable, see above. */
    @StringRes val error: Int? = null,
    /** Format argument for [error] when the message reports an attempt count; null otherwise. */
    val errorAttempts: Int? = null,
    val qrCode: QrBitmap? = null,
    val qrData: String? = null,
    // Flag to indicate if this is from QR scanning
    val isQrScanMode: Boolean = false,
)

/**
 * Global state for accept invitation modal
 */
data class AcceptInvitationModalState(
    val isVisible: Boolean = false,
    val invitation: ConnectionInvitation? = null,
    val profileInitials: String = "",
    val isLoading: Boolean = false,
    /**
     * String resource for the current error, or null. A resource id rather than text: the app
     * ships eleven locales, so the message has to be resolved in the composable.
     */
    @StringRes val error: Int? = null,
)

/**
 * Global state for the "already in your contacts" modal: the scanned code is a contact's, whose chat is [conversationId].
 * A camera scan also offers to say that the code was read in person ([canVerify]).
 */
data class ContactExistsModalState(
    val isVisible: Boolean = false,
    val conversationId: String = "",
    val contactName: String = "",
    val canVerify: Boolean = false,
) {
    // The name is the contact's
    override fun toString(): String = "ContactExistsModalState(isVisible=$isVisible)"
}

/**
 * Global state for create group modal
 */
data class CreateGroupModalState(
    val isVisible: Boolean = false,
    val groupName: String = "",
    val profileInitials: String = "",
    /** The photo picked for the group, set as its picture once the group exists; null keeps the initials. */
    val pictureUri: String? = null,
    val isLoading: Boolean = false,
    /** String resource for the current error, or null — resolved in the composable, see above. */
    @StringRes val error: Int? = null,
    /** The group whose members the new one starts with, our contacts among them, or null for any new group. */
    val sameMembersAs: String? = null,
)

/**
 * Global state for group invite modal (receiving group invite)
 */
data class GroupInviteModalState(
    val isVisible: Boolean = false,
    val invite: IncomingGroupInvite? = null,
    val inviteId: String = "",
    val profileInitials: String = "",
    val isLoading: Boolean = false,
    /** String resource for the current error, or null — resolved in the composable, see above. */
    @StringRes val error: Int? = null,
)
