package com.nyx.nyxchat.ui.invite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.ScanIntake
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.modal.rememberGlobalModalManager
import com.nyx.nyxchat.ui.qrscan.QrScanViewModel
import com.nyx.nyxchat.ui.qrscan.messageRes
import com.nyx.nyxchat.ui.qrscan.rememberScanFlowViewModel
import kotlinx.coroutines.awaitCancellation

/**
 * The invite link confirmation and the connect flow's modals for the whole app, mounted once past
 * the PIN. "Add <name>?" shows over whatever screen is up, with no navigation and no tab switch;
 * Add runs the same flow as a scan, whose naming modal and "invite sent" notice this host shows for
 * a link and a camera code alike. A link that cannot be used is told as a notice, and so is a flow that waits for a connection.
 */
@Composable
fun InviteLinkHost(
    linkViewModel: InviteLinkViewModel = hiltViewModel(),
    scanViewModel: QrScanViewModel = rememberScanFlowViewModel(),
    globalModalManager: GlobalModalManager = rememberGlobalModalManager(),
) {
    val confirm by linkViewModel.confirm.collectAsStateWithLifecycle()
    val scanState by scanViewModel.uiState.collectAsStateWithLifecycle()
    val notifier = LocalInAppNotifier.current

    confirm?.let { link ->
        InviteLinkConfirmationModal(
            name = link.name,
            onConfirm = {
                // While another flow waits for a connection the tap does nothing, and the link stays
                if (!scanState.isConnecting && !scanState.codeEntry.isConnecting) linkViewModel.onConfirmed(link.name)?.let { scanViewModel.onQrCodeScanned(it, ScanIntake.LINK) }
            },
            onDismiss = linkViewModel::onDismissed,
        )
    }

    LaunchedEffect(linkViewModel) {
        linkViewModel.errors.collect { notifier.error(it.messageRes()) }
    }
    LaunchedEffect(scanViewModel) {
        scanViewModel.linkFlowErrors.collect { notifier.error(it.messageRes()) }
    }

    // Up for as long as the wait lasts, on whichever screen the person is
    LaunchedEffect(scanState.isConnecting) {
        if (!scanState.isConnecting) return@LaunchedEffect
        val notice = NyxNotice(NoticeTone.Info, NoticeText(R.string.connection_strip_connecting), isPastPinOnly = true, onDismiss = {})
        notifier.show(notice)
        try {
            awaitCancellation()
        } finally {
            notifier.withdraw(notice)
        }
    }

    // After AUTH the person names the contact; the modal stays up, loading, until the invite was
    // sent or failed
    LaunchedEffect(scanState.showInviteModal) {
        if (scanState.showInviteModal) {
            globalModalManager.showQrScanInviteModal(scanState.scannedContactName) { contactName ->
                scanViewModel.onInviteCompleted(contactName).join()
            }
            scanViewModel.onInviteModalDismissed()
        }
    }

    // The code is a contact's: say so, and after a camera scan offer "verified in person"
    LaunchedEffect(scanState.knownContact) {
        scanState.knownContact?.let { contact ->
            globalModalManager.showContactExistsModal(contact.conversationId, contact.contactName, verifyInPerson = if (contact.verifiable) ({ scanViewModel.onVerifiedInPerson(contact) }) else null)
            scanViewModel.onKnownContactShown()
        }
    }

    // The invite left (or was written and waits for the mediator's answer): say so once
    LaunchedEffect(scanState.connectionFlowComplete) {
        if (scanState.connectionFlowComplete) {
            globalModalManager.showTransientMessage(R.string.qr_scan_invite_sent)
            scanViewModel.onConnectionFlowAcknowledged()
        }
    }
}
