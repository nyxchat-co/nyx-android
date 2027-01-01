package com.nyx.nyxchat.ui.modal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.push.model.GooglePush
import com.nyx.nyxchat.ui.components.AcceptInvitationModal
import com.nyx.nyxchat.ui.components.CreateGroupModal
import com.nyx.nyxchat.ui.components.GroupInviteModal
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.InviteConnectionModal
import com.nyx.nyxchat.ui.icons.NyxIcons
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** Whether any of the modals [GlobalModals] draws is showing. */
@Composable
fun GlobalModalManager.anyModalVisible(showGroupInvite: Boolean): Boolean {
    val invite by inviteModalState.collectAsState()
    val accept by acceptInvitationModalState.collectAsState()
    val contactExists by contactExistsModalState.collectAsState()
    val createGroup by createGroupModalState.collectAsState()
    val distributor by distributorConsentRequest.collectAsState()
    return invite.isVisible || accept.isVisible || contactExists.isVisible || distributor != null || createGroup.isVisible || showGroupInvite
}

/**
 * [content] with the modals of the app on top of it: the modifier it gets blurs it behind a modal that shows, and a group
 * invite shows only while [showGroupInvite] says the person is past onboarding.
 */
@Composable
fun GlobalModalsOver(manager: GlobalModalManager, showGroupInvite: Boolean, content: @Composable (Modifier) -> Unit) {
    val hazeState = remember { HazeState() }
    val groupInvite by manager.groupInviteModalState.collectAsState()
    val anyVisible = manager.anyModalVisible(showGroupInvite && groupInvite.isVisible)
    content(if (anyVisible) Modifier.hazeSource(hazeState) else Modifier)
    GlobalModals(manager, hazeState, showGroupInvite)
}

/**
 * The modals of the app, on top of every screen: a new contact's invitation, an invitation to accept, a contact that
 * exists, the push app's consent, a new group and a group invite. The group invite shows only when
 * [showGroupInvite] says the person is past onboarding.
 */
@Composable
fun GlobalModals(manager: GlobalModalManager, hazeState: HazeState, showGroupInvite: Boolean) {
    val inviteModalState by manager.inviteModalState.collectAsState()
    val acceptInvitationModalState by manager.acceptInvitationModalState.collectAsState()
    val contactExistsModalState by manager.contactExistsModalState.collectAsState()
    val createGroupModalState by manager.createGroupModalState.collectAsState()
    val distributorConsentRequest by manager.distributorConsentRequest.collectAsState()
    val groupInviteModalState by manager.groupInviteModalState.collectAsState()
    val showGroupInviteModal = showGroupInvite && groupInviteModalState.isVisible

    // Global Invite Connection Modal - Available on ALL screens
    if (inviteModalState.isVisible) {
        InviteConnectionModal(
            contactName = inviteModalState.contactName,
            isLoading = inviteModalState.isLoading,
            error = inviteModalState.error,
            errorAttempts = inviteModalState.errorAttempts,
            onContactNameChange = manager::updateContactName,
            onCancel = manager::hideInviteModal,
            onInvite = manager::generateInviteQrCode,
            hazeState = hazeState,
        )
    }

    // Global Accept Invitation Modal - Available on ALL screens
    // Deliberately unlogged: this render path saw the inviter's name and, in the
    // "modal state" dump, the whole invitation object including its DID.
    if (acceptInvitationModalState.isVisible) {
        val invitation = acceptInvitationModalState.invitation
        if (invitation != null) {
            AcceptInvitationModal(
                contactName = invitation.senderName,
                note = invitation.note,
                fromCode = invitation.fromCode,
                isLoading = acceptInvitationModalState.isLoading,
                error = acceptInvitationModalState.error,
                onIgnore = manager::ignoreInvitation,
                onAccept = manager::acceptInvitation,
                hazeState = hazeState,
            )
        }
    }

    // The scanned code is a contact's chat already: no invite, the chat is one tap away
    if (contactExistsModalState.isVisible) {
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.contact_exists_title),
            message = stringResource(R.string.contact_exists_message, contactExistsModalState.contactName),
            primaryButtonText = stringResource(R.string.contact_exists_open_chat),
            secondaryButtonText = stringResource(if (contactExistsModalState.canVerify) R.string.contact_exists_verified_in_person else R.string.button_close),
            icon = NyxIcons.UserCheck,
            onPrimaryClick = manager::openExistingChat,
            onSecondaryClick = if (contactExistsModalState.canVerify) manager::confirmVerifiedInPerson else manager::hideContactExistsModal,
            onDismiss = manager::hideContactExistsModal,
            hazeState = hazeState,
        )
    }

    distributorConsentRequest?.let { request ->
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.push_app_consent_title, request.label),
            // The label is the app's own choice, so the package name under it is what tells two apps apart
            message = stringResource(consentMessageRes(request.googlePush), request.label) + "\n\n" + request.packageName,
            primaryButtonText = stringResource(R.string.push_app_consent_accept, request.label),
            secondaryButtonText = stringResource(R.string.push_app_consent_decline),
            onPrimaryClick = manager::approveDistributor,
            onSecondaryClick = manager::declineDistributor,
            onDismiss = manager::declineDistributor,
            isDismissible = false,
            hazeState = hazeState,
        )
    }

    // Global Create Group Modal - Available on ALL screens
    if (createGroupModalState.isVisible) {
        CreateGroupModal(
            groupName = createGroupModalState.groupName,
            profileInitials = createGroupModalState.profileInitials,
            pictureUri = createGroupModalState.pictureUri,
            isLoading = createGroupModalState.isLoading,
            error = createGroupModalState.error,
            onGroupNameChange = manager::updateGroupName,
            onPictureChosen = manager::updateGroupPicture,
            onCancel = manager::hideCreateGroupModal,
            onCreate = manager::createGroup,
            sameMembersAs = createGroupModalState.sameMembersAs,
            hazeState = hazeState,
        )
    }

    // Global Group Invite Modal - shown once the user is past onboarding
    if (showGroupInviteModal) {
        val invite = groupInviteModalState.invite
        if (invite != null) {
            GroupInviteModal(
                inviterName = invite.shownInviterName,
                groupName = invite.groupName,
                groupId = invite.groupId,
                isLoading = groupInviteModalState.isLoading,
                error = groupInviteModalState.error,
                onIgnore = manager::rejectGroupInvite,
                onDismiss = manager::dismissGroupInvite,
                // The name shared with the group is resolved inside the use case.
                onJoin = manager::acceptGroupInvite,
                hazeState = hazeState,
            )
        }
    }
}

/** Without Google's push the app is not an alternative to anything, so the text does not say "instead of Google". */
internal fun consentMessageRes(googlePush: GooglePush): Int = if (googlePush == GooglePush.ABSENT) R.string.push_app_consent_message_no_google else R.string.push_app_consent_message
