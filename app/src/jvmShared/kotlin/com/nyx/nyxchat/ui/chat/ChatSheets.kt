package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.conversation.DeleteReach
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.model.ChatMenuAction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.components.AttachSheet
import com.nyx.nyxchat.ui.chat.components.ChatTimerSheet
import com.nyx.nyxchat.ui.chat.components.GroupMembersSheet
import com.nyx.nyxchat.ui.chat.components.LeaveGroupConfirmationModal
import com.nyx.nyxchat.ui.chat.components.RemoveGroupMemberConfirmationModal
import com.nyx.nyxchat.ui.chat.components.WhistleAttachmentWarningModal
import com.nyx.nyxchat.ui.chat.components.line
import com.nyx.nyxchat.ui.chat.report.ReportSheet
import com.nyx.nyxchat.ui.components.ChatMenuModal
import com.nyx.nyxchat.ui.components.DeleteConfirmationModal
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.MuteSheet
import com.nyx.nyxchat.ui.components.UnreachableDeleteModal
import com.nyx.nyxchat.ui.components.alsoDeleteChoice
import com.nyx.nyxchat.ui.components.getDeleteConfirmationType
import com.nyx.nyxchat.ui.platform.rememberDocumentPicker
import com.nyx.nyxchat.ui.platform.rememberPhotoPicker
import com.nyx.nyxchat.ui.whistles.components.CloseWhistleConfirmationModal
import dev.chrisbanes.haze.HazeState

/**
 * The sheets and confirmations the ViewModel's flags raise over the chat: the attach sheet with its
 * pickers, the whistle warnings, the member list and its removal, the overflow menu with the
 * contact sheet, and the confirmations and choices that follow from it.
 */
@Composable
internal fun ChatSheets(
    uiState: ChatUiState,
    conversationId: String,
    viewModel: ChatViewModel,
    hazeState: HazeState,
    callEntry: ChatCallEntry,
    onCallClick: (CallMedia) -> Unit,
) {
    val callViewModel: ChatCallViewModel = hiltViewModel()
    val look = LocalChatLook.current
    // The attach sheet's pickers (docs/protocols/attachments.md, "On the device"): the Photo Picker, at most a descriptor's
    // worth of items, photos and videos where a peer receives videos and photos only elsewhere,
    // which needs no storage permission and falls back to GET_CONTENT on API 26-29; and the
    // document picker, whose grants are persistable, so a pick survives a process death until it
    // is prepared. Both hand their URIs to the ViewModel, which reads what each pick is before any
    // row exists.
    val pickPhotos = rememberPhotoPicker(SendAttachmentsUseCase.MAX_ITEMS, viewModel::onPhotosPicked)
    val pickDocuments = rememberDocumentPicker(viewModel::onDocumentsPicked)

    // The attach sheet, from the composer's "+" control. The pickers are launched here, where the
    // activity result contracts live; the camera is the ViewModel's, since it covers the chat. A
    // whistle thread offers only what its organisation receives: the camera and the photos for
    // images, the files for files, and never a video (docs/protocols/attachments.md).
    if (uiState.showAttachSheet) {
        val attach = AttachMenuUi(
            onCamera = if (uiState.offersPhotos && canCapturePhotos) viewModel::onCameraRequested else null,
            onPhotos = if (uiState.offersPhotos) {
                {
                    viewModel.onAttachSheetDismissed()
                    pickPhotos(uiState.offersVideo)
                }
            } else {
                null
            },
            onFiles = if (uiState.offersFiles) {
                {
                    viewModel.onAttachSheetDismissed()
                    pickDocuments()
                }
            } else {
                null
            },
            onDismiss = viewModel::onAttachSheetDismissed,
        )
        look.attachMenu?.invoke(attach) ?: AttachSheet(
            onDismiss = attach.onDismiss,
            onCameraClick = attach.onCamera,
            onPhotosClick = attach.onPhotos,
            onFilesClick = attach.onFiles,
            hazeState = hazeState,
        )
    }

    // A warning Send waits on in a whistle thread (docs/protocols/attachments.md): the photo warning, or a
    // document's sheet with its name choice. It lives in the ViewModel, so a rotation keeps it. The
    // count of warnings left tells each one of a row apart, so each arms its confirm afresh.
    uiState.whistleConfirmation?.let { confirmation ->
        WhistleAttachmentWarningModal(
            warning = confirmation.warning,
            onConfirm = viewModel::onWhistleWarningConfirmed,
            onDismiss = viewModel::onWhistleWarningDismissed,
            documentName = confirmation.displayName,
            keepOriginalName = confirmation.keepOriginalName,
            onKeepOriginalNameChange = viewModel::onKeepOriginalNameChanged,
            stepKey = uiState.whistleConfirmations.size,
            hazeState = hazeState,
        )
    }

    // Member list, opened from the group header
    if (uiState.showMembersSheet) {
        GroupMembersSheet(
            members = uiState.members,
            onDismiss = viewModel::onMembersSheetDismissed,
            // Nobody can be invited into a group we left
            onAddMembersClick = if (uiState.isGroupLeft || !uiState.takesActions) null else viewModel::onAddMembersClicked,
            // Only a member the creator can remove carries the action (`docs/protocols/groups.md`, "Leaving and removal")
            onRemoveMemberClick = viewModel::onRemoveMemberClicked,
            groupName = uiState.conversation?.name.orEmpty(),
            groupId = uiState.conversation?.id.orEmpty(),
            // Only the creator renames the group
            onRenameGroup = if (uiState.canRenameGroup) viewModel::onRenameGroup else null,
            groupPicture = uiState.conversation?.avatarRef,
            onGroupPictureChosen = if (uiState.canRenameGroup) viewModel::onGroupPictureChosen else null,
            hasNoAdmin = uiState.groupAdmin.isGone,
            onNewGroupWithSameMembersClick = if (uiState.groupAdmin.isGone && uiState.takesActions) viewModel::onNewGroupWithSameMembers else null,
            hazeState = hazeState,
        )
    }

    uiState.memberPendingRemoval?.let { member ->
        RemoveGroupMemberConfirmationModal(
            memberName = member.name,
            missesSomeone = uiState.removalMissesSomeone,
            onConfirm = viewModel::onRemoveMemberConfirmed,
            onDismiss = viewModel::onRemoveMemberDismissed,
            hazeState = hazeState,
        )
    }

    // The contact sheet, from the overflow menu of a one-to-one chat
    var showContactInfo by rememberSaveable { mutableStateOf(false) }
    var confirmingBlock by rememberSaveable { mutableStateOf(false) }
    var reporting by rememberSaveable { mutableStateOf(false) }
    // Overflow menu from the header — the same sheet a long press on the chat list raises
    if (uiState.showChatMenu) {
        uiState.conversation?.let { conversation ->
            val menu = ChatMenuUi(
                conversation = conversation,
                callEntry = callEntry,
                headerCalls = headerOffersCall(uiState.isGroup, callEntry),
                timerSecs = uiState.timerSecs,
                onCall = { media ->
                    viewModel.onChatMenuDismissed()
                    onCallClick(media)
                },
                // Every conversation can be searched, a closed one included
                onSearch = { viewModel.onChatMenuActionClicked(ChatMenuAction.SEARCH) },
                // Every conversation has a media screen, a whistle thread and a closed chat included
                onMedia = viewModel::onMediaClicked,
                // Null where the chat cannot have a timer: a whistle, the note to self, a closed chat
                onTimer = if (uiState.canSetTimer) {
                    viewModel::onTimerSheetRequested
                } else {
                    null
                },
                // Null in a group, a whistle, the note to self and a chat that is not live
                onContactInfo = if (conversation.offersContactInfo()) {
                    {
                        viewModel.onChatMenuDismissed()
                        showContactInfo = true
                    }
                } else {
                    null
                },
                // Only an ACTIVE one-to-one chat can be blocked
                onBlock = if (conversation.type == ConversationType.DIRECT && conversation.status == ConversationStatus.ACTIVE) {
                    {
                        viewModel.onChatMenuDismissed()
                        if (conversation.blocked) callViewModel.block(conversationId, false) else confirmingBlock = true
                    }
                } else {
                    null
                },
                // A chat with a person or a group; not a whistle thread, not the note to self
                onReport = if (conversation.type == ConversationType.DIRECT || conversation.type == ConversationType.GROUP) {
                    {
                        viewModel.onChatMenuDismissed()
                        reporting = true
                    }
                } else {
                    null
                },
                // Null for anything that is not a live whistle, which is what keeps the entry
                // off one-to-one chats, groups, and whistles that are already closed.
                onCloseWhistle = if (uiState.canCloseWhistle) {
                    viewModel::onCloseWhistleClicked
                } else {
                    null
                },
                // Null for anything that is not an ACTIVE group, the same way
                onLeaveGroup = if (uiState.canLeaveGroup) {
                    viewModel::onLeaveGroupClicked
                } else {
                    null
                },
                onUseHere = if (uiState.canAskForChat) viewModel::onChatSetupRequested else null,
                onAction = viewModel::onChatMenuActionClicked,
                onDismiss = viewModel::onChatMenuDismissed,
            )
            look.chatMenu?.invoke(menu) ?: ChatMenuModal(
                conversation = conversation,
                onDismiss = menu.onDismiss,
                onActionClick = menu.onAction,
                hazeState = hazeState,
                onCloseWhistleClick = menu.onCloseWhistle,
                onLeaveGroupClick = menu.onLeaveGroup,
                onSearchClick = menu.onSearch,
                blocked = conversation.blocked,
                callEntry = menu.callEntry,
                onCallClick = menu.onCall,
                onBlockClick = menu.onBlock,
                onReportClick = menu.onReport,
                onMediaClick = menu.onMedia,
                onTimerClick = menu.onTimer,
                onContactInfoClick = menu.onContactInfo,
                onUseHereClick = menu.onUseHere,
            )
        }
    }

    uiState.chatSetup?.takeIf { uiState.showChatSetup && !uiState.isBlocked }?.let { setup ->
        ChatSetupModal(
            setup = setup,
            offered = uiState.chatSetupOffered,
            onAccept = viewModel::onChatSetupAccepted,
            onClose = viewModel::onChatSetupClosed,
            hazeState = hazeState,
        )
    }

    if (confirmingBlock) {
        val name = uiState.headerTitle ?: stringResource(R.string.chat_unknown_user)
        InfoModal(
            isVisible = true,
            title = stringResource(R.string.chat_block_title, name),
            message = stringResource(R.string.chat_block_message),
            primaryButtonText = stringResource(R.string.chat_menu_block),
            secondaryButtonText = stringResource(R.string.button_cancel),
            onPrimaryClick = {
                confirmingBlock = false
                callViewModel.block(conversationId, true)
            },
            onSecondaryClick = { confirmingBlock = false },
            onDismiss = { confirmingBlock = false },
            hazeState = hazeState,
        )
    }

    if (reporting) {
        val conversation = uiState.conversation
        ReportSheet(
            name = uiState.headerTitle ?: stringResource(R.string.chat_unknown_user),
            canBlock = conversation != null &&
                conversation.type == ConversationType.DIRECT &&
                conversation.status == ConversationStatus.ACTIVE &&
                !conversation.blocked,
            onBlock = { callViewModel.block(conversationId, true) },
            onDismiss = { reporting = false },
            hazeState = hazeState,
        )
    }

    if (showContactInfo) {
        ContactInfoHost(
            conversationId = conversationId,
            onDismiss = { showContactInfo = false },
            hazeState = hazeState,
        )
    }

    if (uiState.showCloseWhistleConfirmation) {
        CloseWhistleConfirmationModal(
            onConfirm = viewModel::onCloseWhistleConfirmed,
            onDismiss = viewModel::onCloseWhistleDismissed,
            hazeState = hazeState,
        )
    }

    if (uiState.showLeaveGroupConfirmation) {
        LeaveGroupConfirmationModal(
            asAdmin = uiState.leaveAsAdmin,
            onSuccessorChosen = viewModel::onSuccessorChosen,
            onConfirm = viewModel::onLeaveGroupConfirmed,
            onDismiss = viewModel::onLeaveGroupDismissed,
            hazeState = hazeState,
        )
    }

    if (uiState.showTimerSheet) {
        ChatTimerSheet(
            currentSecs = uiState.timerSecs,
            onChoose = viewModel::onTimerOptionChosen,
            onDismiss = viewModel::onTimerSheetDismissed,
            hazeState = hazeState,
        )
    }

    if (uiState.showMuteSheet) {
        MuteSheet(
            onChoose = viewModel::onMuteChosen,
            onDismiss = viewModel::onMuteSheetDismissed,
            hazeState = hazeState,
        )
    }

    if (uiState.showDeleteConfirmation) {
        val conversation = uiState.conversation
        DeleteConfirmationModal(
            isVisible = true,
            // A group not set up here is not left by this delete, so nothing is said of a leave
            itemType = getDeleteConfirmationType(conversation?.type, conversation?.status.takeIf { uiState.chatSetup == null }),
            onDeleteConfirmed = viewModel::onDeleteConfirmed,
            onDismiss = viewModel::onDeleteConfirmationDismissed,
            asAdmin = (uiState.leaveAsAdmin as? LeaveAsAdmin.Choose)?.takeIf { uiState.chatSetup == null },
            onSuccessorChosen = viewModel::onSuccessorChosen,
            hazeState = hazeState,
            // Deleted here only, where the other side cannot be told yet
            alsoDelete = uiState.actingConversation?.takeIf(DeleteReach::offeredFor)?.let { alsoDeleteChoice(count = 1, type = it.type, name = it.displayName) },
        )
    }

    if (uiState.showDeleteUnreachable) {
        UnreachableDeleteModal(
            name = uiState.conversation?.displayName.orEmpty(),
            onTryAgain = { viewModel.onDeleteConfirmed(true) },
            onThisPhoneOnly = { viewModel.onDeleteConfirmed(false) },
            onDismiss = viewModel::onDeleteUnreachableDismissed,
            hazeState = hazeState,
        )
    }

    // A received item's export menu, from a long press on its tile or a tap on a file card, with
    // its confirmation and the launchers of the hand-off and the save (docs/protocols/attachments.md, "On the device")
    AttachmentExportHost(export = viewModel.attachmentExport, hazeState = hazeState)
}

/**
 * What it costs to use a chat of a linked device here, with yes and no. Where it cannot be [offered], why the chat takes no message, with
 * one button to close it.
 */
@Composable
private fun ChatSetupModal(
    setup: ChatSetup,
    offered: Boolean,
    onAccept: () -> Unit,
    onClose: () -> Unit,
    hazeState: HazeState,
) {
    val cost = stringResource(R.string.linked_chat_use_here_cost)
    val message = when {
        !offered -> stringResource(setup.line)
        // A new chat gets there without being asked for
        setup == ChatSetup.BEING_SET_UP -> cost + "\n\n" + stringResource(R.string.linked_chat_use_here_by_itself)
        else -> cost
    }
    InfoModal(
        isVisible = true,
        title = stringResource(if (offered) R.string.linked_chat_use_here else R.string.linked_chat_not_set_up_title),
        message = message,
        primaryButtonText = stringResource(if (offered) R.string.linked_chat_yes else R.string.button_close),
        secondaryButtonText = if (offered) stringResource(R.string.linked_chat_no) else null,
        onPrimaryClick = if (offered) onAccept else onClose,
        onSecondaryClick = onClose,
        onDismiss = onClose,
        hazeState = hazeState,
    )
}
