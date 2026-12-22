package com.nyx.nyxchat.ui.chat

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentRequest
import com.nyx.nyxchat.domain.attachment.model.ExportAttachmentResult
import com.nyx.nyxchat.domain.attachment.model.ExportHandover
import com.nyx.nyxchat.domain.attachment.model.ExportRefusal
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.domain.attachment.model.SaveDocument
import com.nyx.nyxchat.domain.attachment.usecase.ExportAttachmentUseCase
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The export menu of one item: the actions it offers, in the order the menu lists them, the
 * confirmation an "Open with" or a "Share" of it asks for first (`docs/protocols/attachments.md`, "On the device"), and the
 * document a "Save to device" creates, named and typed by the data layer from what the bytes are
 *; there whenever the menu lists the save.
 */
@Immutable
data class ExportMenuUi(
    val item: AttachmentUi,
    val actions: List<ExportAction>,
    val warning: ExportWarning,
    val save: SaveDocument?,
)

/** "Open with" or "Share" of [attachmentId], waiting for the user to confirm [warning]. */
@Immutable
data class ExportConfirmationUi(
    val attachmentId: String,
    val action: ExportAction,
    val warning: ExportWarning,
)

/**
 * "Save to device" of [attachmentId]: the document SAF `CreateDocument` creates, of [mediaType]
 * (what the item's bytes are, or `application/octet-stream`) and named [fileName] until the user
 * renames it, both from the item's [SaveDocument].
 */
@Immutable
data class ExportSaveRequest(
    val attachmentId: String,
    val mediaType: String,
    val fileName: String,
) {
    /** The id only: the name and the type stay out of a log. */
    override fun toString(): String = "ExportSaveRequest(attachmentId=$attachmentId)"
}

/** What the screen starts in another app: a hand-off to "Open with" or "Share", or the document picker of a save. */
@Immutable
sealed interface ExportLaunch {
    data class Handover(val handover: ExportHandover) : ExportLaunch

    data class Save(val request: ExportSaveRequest) : ExportLaunch
}

/**
 * Where an export stands on a screen, held by its ViewModel so a rotation keeps it.
 *
 * @property menu the export menu, while it is up.
 * @property confirmation the confirmation of an "Open with" or a "Share", while it is up.
 * @property launch what the screen is to start now: it starts it once and reports that it did.
 * @property awaiting what was started and has not returned yet: a hand-off whose copy goes when
 *   the other app returns, or the document picker of a save.
 * @property preparing a hand-off's copy or a save is being written: the screen says so, since a
 *   tap meanwhile is dropped.
 */
@Immutable
data class AttachmentExportUi(
    val menu: ExportMenuUi? = null,
    val confirmation: ExportConfirmationUi? = null,
    val launch: ExportLaunch? = null,
    val awaiting: ExportLaunch? = null,
    val preparing: Boolean = false,
)

/**
 * Takes an item out of the app at the user's tap (`docs/protocols/attachments.md`, "On the device"), for the chat
 * and for the viewer alike:
 *
 * 1. [open] asks what the item offers and raises the menu with it.
 * 2. "Open with" and "Share" ask for the item's confirmation first, when it has one ([confirm],
 *    [dismissConfirmation]); then the item is copied for the hand-off, which the screen starts in
 *    the other app ([ExportLaunch.Handover]). When that app returns, the copy is deleted
 *    ([onHandoverReturned]).
 * 3. "Save to device" has the screen start SAF `CreateDocument` ([ExportLaunch.Save]); the content
 *    goes into the document the user created ([onDocumentCreated]).
 *
 * The use case checks every action again, whatever the menu showed. A refusal or a failure is told
 * through [onMessage] as a string resource; nothing is told while the session is locked, since the
 * PIN screen says so. One export runs at a time: a tap while one is being prepared is dropped, and
 * [AttachmentExportUi.preparing] shows that one is.
 *
 * Something starts in another app only while the screen is resumed ([onScreenActive]): a hand-off
 * whose copy is ready after the user left the screen is not started when they come back, possibly
 * after the copy has expired, but its copy is deleted at once.
 *
 * @param contracts how the screen starts a hand-off; it names no data type.
 */
class AttachmentExportController(
    private val scope: CoroutineScope,
    private val exportAttachment: ExportAttachmentUseCase,
    val contracts: ExportHandoverContracts,
    private val onMessage: (Int) -> Unit,
) {

    private val _state = MutableStateFlow(AttachmentExportUi())
    val state: StateFlow<AttachmentExportUi> = _state.asStateFlow()

    private var job: Job? = null

    /** Whether the screen is resumed, as it reports through [onScreenActive]. */
    private var screenActive = false

    /**
     * Raises the menu of [item] with what it offers; nothing for an item that offers nothing. A
     * save is listed only with the document it creates. A [preselected] action is chosen at once,
     * for a screen that has its own button for it; one the item does not offer is dropped.
     */
    fun open(item: AttachmentUi, preselected: ExportAction? = null) {
        if (AttachmentAction.EXPORT !in item.actions) return
        exportOnce {
            val offered = exportAttachment(ExportAttachmentRequest.Options(item.id)) as? ExportAttachmentResult.Offered ?: return@exportOnce
            val options = offered.options
            val actions = MENU_ORDER.filter { it in options.actions && (it != ExportAction.SAVE || options.save != null) }
            if (actions.isEmpty()) {
                Logger.d(TAG, "Nothing to export")
                return@exportOnce
            }
            // A screen with its own button never shows the menu: an action the item does not offer is dropped
            if (preselected != null && preselected !in actions) return@exportOnce
            _state.update { it.copy(menu = ExportMenuUi(item, actions, options.warning, options.save)) }
        }
        // Chosen once the menu's export has ended, since a hand-off is an export of its own
        preselected?.let { action -> job?.invokeOnCompletion { cause -> if (cause == null) choose(action) } }
    }

    fun dismissMenu() {
        _state.update { it.copy(menu = null) }
    }

    /**
     * [action] from the menu: a save starts the document picker with the menu's document, and an
     * "Open with" or a "Share" asks for the item's confirmation, or hands the item over at once
     * when it has none.
     */
    fun choose(action: ExportAction) {
        val menu = _state.value.menu ?: return
        if (action !in menu.actions) return
        _state.update { it.copy(menu = null) }
        val item = menu.item
        when (action) {
            ExportAction.SAVE -> menu.save?.let { document ->
                _state.update { it.copy(launch = ExportLaunch.Save(ExportSaveRequest(item.id, document.mediaType, document.fileName))) }
            }
            ExportAction.OPEN_WITH, ExportAction.SHARE -> if (menu.warning == ExportWarning.NONE) {
                handOver(item.id, action)
            } else {
                _state.update { it.copy(confirmation = ExportConfirmationUi(item.id, action, menu.warning)) }
            }
        }
    }

    /** The user confirmed: the item is copied and handed over. */
    fun confirm() {
        val confirmation = _state.value.confirmation ?: return
        _state.update { it.copy(confirmation = null) }
        handOver(confirmation.attachmentId, confirmation.action)
    }

    /** The user said no: nothing is copied and nothing leaves. */
    fun dismissConfirmation() {
        _state.update { it.copy(confirmation = null) }
    }

    /**
     * The screen was resumed ([active] true) or left it. Leaving drops what the screen had not
     * started yet, so it does not start later out of context: a hand-off's copy is deleted at once,
     * and a save's document picker is not raised.
     */
    fun onScreenActive(active: Boolean) {
        screenActive = active
        if (active) return
        val launch = _state.value.launch ?: return
        _state.update { it.copy(launch = null) }
        Logger.d(TAG, "Screen left before the export started")
        if (launch is ExportLaunch.Handover) finish(launch.handover)
    }

    /** The screen started [AttachmentExportUi.launch]: from now on it waits for the result. */
    fun onLaunched() {
        _state.update { it.copy(launch = null, awaiting = it.launch ?: it.awaiting) }
    }

    /**
     * The screen could not start [AttachmentExportUi.launch]: no app takes the intent. A hand-off's
     * copy is deleted at once.
     */
    fun onLaunchFailed() {
        val launch = _state.value.launch ?: return
        _state.update { it.copy(launch = null) }
        when (launch) {
            is ExportLaunch.Handover -> {
                finish(launch.handover)
                onMessage(if (launch.handover.action == ExportAction.OPEN_WITH) R.string.attachment_export_no_app else R.string.attachment_export_share_failed)
            }
            is ExportLaunch.Save -> onMessage(R.string.attachment_export_save_failed)
        }
    }

    /** The other app returned from the hand-off: its copy is deleted now. */
    fun onHandoverReturned() {
        val awaiting = _state.value.awaiting as? ExportLaunch.Handover ?: return
        _state.update { it.copy(awaiting = null) }
        finish(awaiting.handover)
    }

    /**
     * The document picker returned [documentUri], or null when the user backed out, which saves
     * nothing and says nothing.
     */
    fun onDocumentCreated(documentUri: String?) {
        val awaiting = _state.value.awaiting as? ExportLaunch.Save ?: return
        _state.update { it.copy(awaiting = null) }
        if (documentUri == null) return
        exportOnce(preparing = true) {
            when (val result = exportAttachment(ExportAttachmentRequest.Save(awaiting.request.attachmentId, documentUri))) {
                ExportAttachmentResult.Saved -> onMessage(R.string.attachment_export_saved)
                is ExportAttachmentResult.Refused -> refused(result.reason, R.string.attachment_export_save_failed)
                else -> Unit
            }
        }
    }

    /**
     * Copies the item for [action] and has the screen start the hand-off, or, when the user left
     * the screen while it was being copied, deletes the copy at once.
     */
    private fun handOver(attachmentId: String, action: ExportAction) {
        exportOnce(preparing = true) {
            when (val result = exportAttachment(ExportAttachmentRequest.HandOver(attachmentId, action))) {
                is ExportAttachmentResult.HandedOver -> if (screenActive) {
                    _state.update { it.copy(launch = ExportLaunch.Handover(result.handover)) }
                } else {
                    Logger.d(TAG, "Screen left before the hand-off was ready")
                    finish(result.handover)
                }
                is ExportAttachmentResult.Refused -> refused(result.reason, if (action == ExportAction.OPEN_WITH) R.string.attachment_export_open_failed else R.string.attachment_export_share_failed)
                else -> Unit
            }
        }
    }

    /** The copy of [handover] goes; this runs even while another export is being prepared. */
    private fun finish(handover: ExportHandover) {
        scope.launch {
            try {
                exportAttachment(ExportAttachmentRequest.Finished(handover))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The type only: the copy still goes at its 10 minutes and at the lock
                Logger.w(TAG, "Export copy not deleted: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun refused(reason: ExportRefusal, messageRes: Int) {
        Logger.d(TAG, "Export refused: ${reason.name}")
        // The PIN screen tells a locked session; anything else gets the action's short line
        if (reason != ExportRefusal.LOCKED) onMessage(messageRes)
    }

    /**
     * Runs [block] as the one export in flight; a second while one runs is dropped. A [preparing]
     * one, a copy or a save, is shown as [AttachmentExportUi.preparing] while it runs.
     */
    private fun exportOnce(preparing: Boolean = false, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        if (preparing) _state.update { it.copy(preparing = true) }
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Export failed: ${e.javaClass.simpleName}")
                onMessage(R.string.attachment_state_unopenable)
            } finally {
                if (preparing) _state.update { it.copy(preparing = false) }
            }
        }
    }

    private companion object {
        const val TAG = "AttachmentExport"

        /** The menu's order: the two that leave for another app, then the save. */
        val MENU_ORDER = listOf(ExportAction.OPEN_WITH, ExportAction.SHARE, ExportAction.SAVE)
    }
}
