package com.nyx.nyxchat.ui.selection

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.conversation.DeleteReach
import com.nyx.nyxchat.domain.conversation.usecase.ChangeConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.ObserveGroupAdminUseCase
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.domain.hidden.usecase.IsHiddenCodeSetUseCase
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.hidden.usecase.SetHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationActions
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.chat.LeaveAsAdmin
import com.nyx.nyxchat.ui.chat.leaveAsAdminOf
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.hidden.SecretCodeError
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.security.PinStepUp
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a list shows of its selection. Conversation ids stay out of [toString].
 *
 * [fromSheet] marks a selection made only to run one action on a single row from the sheet of a
 * recent contact: the list does not enter selection mode for it ([isSelecting]).
 */
data class ConversationSelectionState(
    val selectedIds: Set<String> = emptySet(),
    val actions: List<ConversationAction> = emptyList(),
    /** The destructive action waiting for its one confirmation, for the whole selection. */
    val pendingConfirmation: ConversationAction? = null,
    /** Mute was chosen and the sheet that asks for how long is up, for the whole selection. */
    val askingMute: Boolean = false,
    /** The sheet that asks the secret code is up, for a hide or for a hidden note to self. */
    val awaitingCode: Boolean = false,
    /** A hide or a hidden note was asked, the PIN passed and no secret code exists yet: the sheet that sets one is up. */
    val awaitingNewCode: Boolean = false,
    val newCodeError: SecretCodeError? = null,
    val fromSheet: Boolean = false,
    /** The type and status of the one selected row, which words its confirmation; null for several rows. */
    val soleType: ConversationType? = null,
    val soleStatus: ConversationStatus? = null,
    /** The name of the one selected row, which words the "also delete for ..." choice; null for several rows. */
    val soleName: String? = null,
    /** At least one selected row has another side a delete can ask to delete too ([DeleteReach]). */
    val deleteReachesOtherSide: Boolean = false,
    /** The name of the whistle whose organisation could not be asked, while the dialog that says so is up. */
    val unreachableName: String? = null,
    /** The delete that waits is of one group we are the admin of: who takes over, as leaving asks. */
    val asAdmin: LeaveAsAdmin.Choose? = null,
    /** The delete that waits is of several chats, with a group we are the admin of among them. */
    val passesAdminOn: Boolean = false,
) {
    val hasUnreachable: Boolean get() = unreachableName != null

    /** The list is in selection mode: checkmarks, the count in the top bar and the action bar. */
    val isSelecting: Boolean get() = selectedIds.isNotEmpty() && !fromSheet

    val count: Int get() = selectedIds.size

    override fun toString(): String = "ConversationSelectionState(count=$count, actions=$actions, pending=$pendingConfirmation, askingMute=$askingMute, " +
        "awaitingCode=$awaitingCode, awaitingNewCode=$awaitingNewCode, newCodeError=$newCodeError, fromSheet=$fromSheet, soleType=$soleType)"
}

/** Builds the selection of one list screen on its view model's scope. */
class ConversationSelectionFactory @Inject constructor(
    private val deleteConversation: DeleteConversationUseCase,
    private val closeWhistle: CloseWhistleUseCase,
    private val change: ChangeConversationsUseCase,
    private val isHiddenCodeSet: IsHiddenCodeSetUseCase,
    private val setHiddenCode: SetHiddenCodeUseCase,
    private val matchHiddenCode: MatchHiddenCodeUseCase,
    private val pinStepUp: PinStepUp,
    private val errorHandler: ErrorHandler,
    private val globalModalManager: GlobalModalManager,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val appScope: CoroutineScope,
    private val spacing: ChatSpacing,
    private val chatSetup: ObserveChatSetupUseCase,
    private val groupMembers: GetGroupMembersUseCase,
    private val groupAdmin: ObserveGroupAdminUseCase,
) {
    /** A selection for the list of a view model running on [scope]; [inHiddenList] swaps hide for reveal. */
    fun create(scope: CoroutineScope, inHiddenList: Boolean = false): ConversationSelection = ConversationSelection(
        scope = scope,
        appScope = appScope,
        ioDispatcher = ioDispatcher,
        inHiddenList = inHiddenList,
        deleteConversation = deleteConversation,
        closeWhistle = closeWhistle,
        change = change,
        isHiddenCodeSet = isHiddenCodeSet,
        setHiddenCode = setHiddenCode,
        matchHiddenCode = matchHiddenCode,
        errorHandler = errorHandler,
        globalModalManager = globalModalManager,
        stepUp = pinStepUp.prompt(scope),
        spacing = spacing,
        notReady = chatSetup.notReady(),
        askAdmin = ::asksAsAdmin,
    )

    private suspend fun asksAsAdmin(groupId: String): LeaveAsAdmin.Choose? {
        val admin = groupAdmin(groupId).first()
        if (!admin.leavesOthers) return null
        val members = groupMembers(groupId).first().map { GroupMemberUi(groupDid = it.groupDid, name = it.name, isSelf = false) }
        return leaveAsAdminOf(admin, members, chosen = null) as? LeaveAsAdmin.Choose
    }
}

/**
 * The multi-select of the chat list, the Whistles list, the archive and the hidden list: a long press enters it
 * with that row selected, a tap toggles, deselecting the last row leaves it. The actions it offers
 * are [ConversationActions.available] for the rows selected; destructive ones ask one confirmation
 * for the whole selection. Every action that finishes leaves selection mode.
 *
 * Hide asks the secret code ([askCode]). With no code set it asks the PIN instead, followed by the
 * sheet that sets one, and the code and the first hide are one transaction
 * ([SetHiddenCodeUseCase]). A wrong code and a dismissed sheet end the same way: nothing runs and
 * nothing is said.
 *
 * A write or delete that fails is told to the person once per action, as a banner; a selection that
 * is left half-done is no silent success.
 *
 * Main thread only. Bulk writes and per-conversation deletes run on [ioDispatcher]; the confirmed
 * deletes and closes run on the application scope, so leaving the list (Back from the hidden list,
 * the app lock) does not stop them half-way.
 */
class ConversationSelection internal constructor(
    private val scope: CoroutineScope,
    /** Runs the confirmed deletes and closes, which the list's own [scope] ending must not cut short. */
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val inHiddenList: Boolean,
    private val deleteConversation: DeleteConversationUseCase,
    private val closeWhistle: CloseWhistleUseCase,
    private val change: ChangeConversationsUseCase,
    private val isHiddenCodeSet: IsHiddenCodeSetUseCase,
    private val setHiddenCode: SetHiddenCodeUseCase,
    private val matchHiddenCode: MatchHiddenCodeUseCase,
    /** Where a failed action is told to the person: the banner. */
    private val errorHandler: ErrorHandler,
    /** Where a delete that asked the other side to erase its copy says so; the list may be gone by then. */
    private val globalModalManager: GlobalModalManager,
    /** The PIN prompt that comes before the first secret code; the host draws it with `PinStepUpHost`. */
    val stepUp: PinStepUpPrompt,
    private val clock: () -> Long = System::currentTimeMillis,
    private val spacing: ChatSpacing,
    notReady: Flow<Set<String>> = emptyFlow(),
    /** What the delete of a group's chat asks of us when we are its admin ([LeaveAsAdmin.Choose]). */
    private val askAdmin: suspend (groupId: String) -> LeaveAsAdmin.Choose? = { null },
) {
    private val _state = MutableStateFlow(ConversationSelectionState())
    val state: StateFlow<ConversationSelectionState> = _state.asStateFlow()

    private var selected: Map<String, Conversation> = emptyMap()

    /** The chats a linked device cannot write in yet: a delete there is of this device's copy only. */
    private var unready: Set<String> = emptySet()

    /** The whistle a delete for everyone could not ask, kept while its dialog is up. */
    private var unreachable: Conversation? = null
    private var fromSheet = false

    /** The ids a hide was asked for, kept while the sheet for a new code is up. */
    private var pendingHide: List<String> = emptyList()

    /** What runs once the new code is saved, for a hidden note that was asked while no code existed. */
    private var afterNewCode: (() -> Unit)? = null
    private var isSavingCode = false

    /** What the right code runs, while the sheet that asks for it is up. */
    private var onRightCode: (() -> Unit)? = null
    private var isCheckingCode = false

    init {
        scope.launch {
            notReady.catch { Logger.w(TAG, "The chats not set up could not be read: ${it.javaClass.simpleName}") }.collect {
                unready = it
                if (selected.isNotEmpty()) publish()
            }
        }
    }

    /** Whether a delete of [conversation] can ask its other side too. */
    private fun reaches(conversation: Conversation) = conversation.id !in unready && DeleteReach.offeredFor(conversation)

    /** The list's rows changed: a selected row that is gone leaves the selection, the others are refreshed. */
    fun onRowsChanged(rows: List<Conversation>) {
        if (selected.isEmpty() || fromSheet) return
        val byId = rows.associateBy { it.id }
        val refreshed = LinkedHashMap<String, Conversation>()
        selected.keys.forEach { id -> byId[id]?.let { refreshed[id] = it } }
        if (refreshed.isEmpty()) {
            exit()
        } else {
            selected = refreshed
            publish()
        }
    }

    /** A long press: enters selection mode with [conversation] selected, or toggles it when already in it. */
    fun onLongPress(conversation: Conversation) {
        toggle(conversation)
    }

    /** A tap on a row. True when it was taken as a toggle because the list is in selection mode. */
    fun onRowTap(conversation: Conversation): Boolean {
        if (!_state.value.isSelecting) return false
        toggle(conversation)
        return true
    }

    /** Selects every row of [rows]. */
    fun selectAll(rows: List<Conversation>) {
        if (rows.isEmpty()) return
        fromSheet = false
        selected = LinkedHashMap<String, Conversation>().also { map -> rows.forEach { map[it.id] = it } }
        publish()
    }

    /** Leaves selection mode and drops everything pending. */
    fun exit() {
        selected = emptyMap()
        fromSheet = false
        pendingHide = emptyList()
        afterNewCode = null
        isSavingCode = false
        onRightCode = null
        isCheckingCode = false
        _state.value = ConversationSelectionState()
    }

    /** Runs [action] on the selection, or asks its confirmation first when it is destructive. */
    fun onAction(action: ConversationAction) {
        val targets = selected.values.toList()
        if (targets.isEmpty() || action !in _state.value.actions) return
        when (action) {
            ConversationAction.DELETE -> confirmDelete(targets)
            ConversationAction.CLOSE_WHISTLE -> _state.update { it.copy(pendingConfirmation = action) }
            ConversationAction.HIDE -> startHide(targets.map { it.id })
            ConversationAction.MUTE -> _state.update { it.copy(askingMute = true) }
            else -> runOnSelection { runBulk(action, it) }
        }
    }

    /**
     * Asks the delete's confirmation, and then looks at the groups we are in among [targets]: one such group alone that we are the
     * admin of asks who takes over, and among several the dialog says what becomes of it. Confirmed before that is read, the
     * group goes to the member who has been in it the longest, who is the one the choice would have shown picked.
     */
    private fun confirmDelete(targets: List<Conversation>) {
        _state.update { it.copy(pendingConfirmation = ConversationAction.DELETE) }
        val groups = targets.filter { it.type == ConversationType.GROUP && it.status == ConversationStatus.ACTIVE && it.id !in unready }
        if (groups.isEmpty()) return
        val asked = _state.value.selectedIds
        scope.launch {
            val asAdmin = try {
                groups.firstNotNullOfOrNull { askAdmin(it.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The admin of a group could not be read: ${e.javaClass.simpleName}")
                null
            } ?: return@launch
            val alone = targets.size == 1
            _state.update {
                // Nothing is added to a question that was answered, dropped or asked of other chats meanwhile
                if (it.pendingConfirmation != ConversationAction.DELETE || it.selectedIds != asked) return@update it
                it.copy(asAdmin = asAdmin.takeIf { alone }, passesAdminOn = !alone)
            }
        }
    }

    /** The member picked to take over the group whose chat is being deleted. */
    fun onSuccessorChosen(memberGroupDid: String) {
        _state.update { it.copy(asAdmin = it.asAdmin?.copy(chosen = memberGroupDid)) }
    }

    /** The mute sheet's choice: mutes the whole selection for [duration]. */
    fun onMuteChosen(duration: MuteDuration) {
        val mutedUntil = duration.until(clock())
        runOnSelection { change.mute(it, mutedUntil) }
    }

    /** The mute sheet was dismissed: nothing is muted, and the selection stays. */
    fun onDismissMute() {
        if (fromSheet) exit() else _state.update { it.copy(askingMute = false) }
    }

    /** Leaves selection mode, then runs [block] on the ids that were selected; a failure is told once. */
    private fun runOnSelection(block: suspend (List<String>) -> Unit) {
        val ids = selected.keys.toList()
        exit()
        scope.launch {
            try {
                withContext(ioDispatcher) { block(ids) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A conversation action failed: ${e.javaClass.simpleName}")
                tellFailed(R.string.error_conversation_update_failed)
            }
        }
    }

    /** One action on a single row, for the sheet of a recent contact: the same rules and the same confirmation. */
    fun actOn(conversation: Conversation, action: ConversationAction) {
        fromSheet = true
        selected = linkedMapOf(conversation.id to conversation)
        publish()
        onAction(action)
    }

    /**
     * The one confirmation was given: deletes or closes every selected row, one conversation at a
     * time. [alsoOnOtherSide] asks the other side of each row that has one to delete too.
     */
    fun onConfirm(alsoOnOtherSide: Boolean = false) {
        val action = _state.value.pendingConfirmation ?: return
        val targets = selected.values.toList()
        val successor = _state.value.asAdmin?.chosen
        exit()
        appScope.launch {
            val failed = withContext(ioDispatcher) {
                when (action) {
                    ConversationAction.DELETE -> if (spacing.isMaximum && targets.size > 1) {
                        deleteInTurns(targets, alsoOnOtherSide)
                    } else {
                        targets.count { target ->
                            val also = alsoOnOtherSide && target.id !in unready
                            val outcome = deleteOne(target, also) { deleteConversation(target.id, also, successor) }
                            // Alone, an unreachable whistle asks the person what to do; among others it counts as a failure
                            if (outcome == DeleteOutcome.UNREACHABLE && targets.size == 1) {
                                askUnreachable(target)
                                false
                            } else {
                                outcome.isFailure
                            }
                        }
                    }
                    ConversationAction.CLOSE_WHISTLE ->
                        targets
                            .filter { it.type == ConversationType.WHISTLE && it.status != ConversationStatus.CLOSED }
                            .count { !closeOne(it) }
                    else -> 0
                }
            }
            // One line for the whole selection, however many of its rows failed
            if (failed > 0) {
                tellFailed(if (action == ConversationAction.DELETE) R.string.error_conversation_delete_failed else R.string.error_whistle_close_failed)
            }
        }
    }

    /**
     * Deletes [targets] at Maximum, where what each delete tells goes a gap after the last ([ChatSpacing]): every chat is
     * deleted here first, so an app that closes during a gap loses none of it. A delete that tells nobody waits for no turn.
     *
     * @return how many failed
     */
    private suspend fun deleteInTurns(targets: List<Conversation>, alsoOnOtherSide: Boolean): Int {
        var failed = 0
        val stored = targets.mapNotNull { target ->
            try {
                target to deleteConversation.store(target.id, alsoOnOtherSide && target.id !in unready)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Failed to delete a conversation: ${e.javaClass.simpleName}")
                failed++
                null
            }
        }
        val (telling, quiet) = stored.partition { (target, _) -> target.type == ConversationType.GROUP || alsoOnOtherSide && reaches(target) }
        val send: suspend (Pair<Conversation, DeleteConversationUseCase.Stored>) -> Unit = { (target, delete) ->
            if (deleteOne(target, alsoOnOtherSide && target.id !in unready) { delete.send() }.isFailure) failed++
        }
        quiet.forEach { send(it) }
        spacing.inTurn(telling, { (target, _) -> target.participants.firstOrNull { it.isCurrentUser }?.userId }, turn = send)
        return failed
    }

    /** The unreachable whistle's dialog: ask the organisation again. */
    fun onRetryUnreachable() = deleteUnreachable(alsoOnOtherSide = true)

    /** The unreachable whistle's dialog: delete on this phone only. */
    fun onDeleteUnreachableLocally() = deleteUnreachable(alsoOnOtherSide = false)

    /** The unreachable whistle's dialog was dismissed: nothing was deleted. */
    fun onDismissUnreachable() {
        unreachable = null
        _state.update { it.copy(unreachableName = null) }
    }

    private fun deleteUnreachable(alsoOnOtherSide: Boolean) {
        val target = unreachable ?: return
        onDismissUnreachable()
        appScope.launch {
            when (withContext(ioDispatcher) { deleteOne(target, alsoOnOtherSide) }) {
                DeleteOutcome.UNREACHABLE -> askUnreachable(target)
                DeleteOutcome.FAILED -> tellFailed(R.string.error_conversation_delete_failed)
                DeleteOutcome.DONE, DeleteOutcome.TOLD -> Unit
            }
        }
    }

    /** The confirmation was dismissed: nothing runs, and the selection stays. */
    fun onDismissConfirm() {
        if (fromSheet) exit() else _state.update { it.copy(pendingConfirmation = null, asAdmin = null, passesAdminOn = false) }
    }

    /**
     * Puts up the sheet that asks the secret code; [onRight] runs once, only when it is the right
     * one. With no code set there is none to ask: the PIN and the sheet that sets a code come
     * first, and [onRight] runs when the code is saved.
     */
    fun askCode(onRight: () -> Unit) {
        checkCodeSet(
            whenSet = { showCodeSheet(onRight) },
            whenNotSet = { askNewCode(emptyList(), onRight) },
        )
    }

    /**
     * The code typed into the sheet. A wrong one closes it like a dismissal does; the answer of a
     * sheet that was closed or left meanwhile is dropped.
     */
    fun onCode(code: String) {
        val onRight = onRightCode ?: return
        if (isCheckingCode) return
        isCheckingCode = true
        scope.launch {
            val right = matchHiddenCode(code)
            isCheckingCode = false
            if (onRightCode !== onRight) return@launch
            if (right) {
                onRightCode = null
                _state.update { it.copy(awaitingCode = false) }
                onRight()
            } else {
                onCodeDismissed()
            }
        }
    }

    /** The code sheet was dismissed, or the code was wrong: nothing runs. */
    fun onCodeDismissed() {
        onRightCode = null
        if (fromSheet) exit() else _state.update { it.copy(awaitingCode = false) }
    }

    /**
     * The two entries of a new secret code. A valid, equal pair is saved together with the first
     * hide in one transaction; anything else sets [ConversationSelectionState.newCodeError].
     */
    fun onNewCode(code: String, repeat: String) {
        if (!_state.value.awaitingNewCode || isSavingCode) return
        if (!HiddenCodePolicy.isValid(code)) return failNewCode(SecretCodeError.INVALID)
        if (code != repeat) return failNewCode(SecretCodeError.MISMATCH)
        val ids = pendingHide
        isSavingCode = true
        scope.launch {
            try {
                withContext(ioDispatcher) { setHiddenCode(code, ids) }
                val then = afterNewCode
                exit()
                then?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isSavingCode = false
                failNewCode(SecretCodeError.FAILED)
            }
        }
    }

    /** The sheet for a new code was dismissed: nothing is hidden and no code is set. */
    fun onNewCodeDismissed() {
        pendingHide = emptyList()
        afterNewCode = null
        if (fromSheet) exit() else _state.update { it.copy(awaitingNewCode = false, newCodeError = null) }
    }

    private fun toggle(conversation: Conversation) {
        val next = LinkedHashMap(if (fromSheet) emptyMap() else selected)
        fromSheet = false
        if (next.remove(conversation.id) == null) next[conversation.id] = conversation
        if (next.isEmpty()) {
            exit()
        } else {
            selected = next
            publish()
        }
    }

    private fun publish() {
        val rows = selected.values.toList()
        _state.update {
            it.copy(
                selectedIds = rows.mapTo(LinkedHashSet()) { row -> row.id },
                actions = ConversationActions.available(rows, inHiddenList),
                fromSheet = fromSheet,
                soleType = rows.singleOrNull()?.type,
                // A group not set up here is not left by a delete, so nothing is said of a leave
                soleStatus = rows.singleOrNull()?.takeIf { it.id !in unready }?.status,
                soleName = rows.singleOrNull()?.displayName,
                deleteReachesOtherSide = rows.any(::reaches),
            )
        }
    }

    private fun failNewCode(error: SecretCodeError) {
        _state.update { it.copy(newCodeError = error) }
    }

    private fun startHide(ids: List<String>) {
        checkCodeSet(
            whenSet = { showCodeSheet { hide(ids) } },
            whenNotSet = { askNewCode(ids, then = null) },
        )
    }

    private fun showCodeSheet(onRight: () -> Unit) {
        onRightCode = onRight
        _state.update { it.copy(awaitingCode = true) }
    }

    /** The PIN, then the sheet that sets the first code, which also hides [ids]. */
    private fun askNewCode(ids: List<String>, then: (() -> Unit)?) {
        stepUp.require(onDismissed = { if (fromSheet) exit() }) {
            pendingHide = ids
            afterNewCode = then
            _state.update { it.copy(awaitingNewCode = true, newCodeError = null) }
        }
    }

    private fun checkCodeSet(whenSet: () -> Unit, whenNotSet: () -> Unit) {
        scope.launch {
            try {
                if (withContext(ioDispatcher) { isHiddenCodeSet() }) whenSet() else whenNotSet()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A conversation action failed: ${e.javaClass.simpleName}")
                tellFailed(R.string.error_conversation_update_failed)
            }
        }
    }

    private fun hide(ids: List<String>) {
        scope.launch {
            try {
                withContext(ioDispatcher) { change.hide(ids, true) }
                exit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A conversation action failed: ${e.javaClass.simpleName}")
                tellFailed(R.string.error_conversation_update_failed)
            }
        }
    }

    private fun tellFailed(@StringRes messageRes: Int) {
        errorHandler.handleError(AppError.ActionFailed(messageResId = messageRes))
    }

    private suspend fun runBulk(action: ConversationAction, ids: List<String>) {
        when (action) {
            ConversationAction.PIN -> change.pin(ids, true)
            ConversationAction.UNPIN -> change.pin(ids, false)
            ConversationAction.UNMUTE -> change.mute(ids, null)
            ConversationAction.ARCHIVE -> change.archive(ids, true)
            ConversationAction.UNARCHIVE -> change.archive(ids, false)
            ConversationAction.MARK_READ -> change.markRead(ids)
            ConversationAction.MARK_UNREAD -> change.markUnread(ids, true)
            ConversationAction.UNHIDE -> change.hide(ids, false)
            ConversationAction.MUTE, ConversationAction.HIDE, ConversationAction.CLOSE_WHISTLE, ConversationAction.DELETE -> Unit
        }
    }

    /** [TOLD]: not deleted, and the person has been told why, so the batch's own line does not count it. */
    private enum class DeleteOutcome {
        DONE,
        FAILED,
        UNREACHABLE,
        TOLD,
        ;

        val isFailure: Boolean get() = this == FAILED || this == UNREACHABLE
    }

    /**
     * Deletes one conversation, for everyone when [alsoOnOtherSide] and the row has another side.
     * A failure is told once for the batch by the caller; a whistle whose organisation could not be
     * asked is deleted nowhere.
     */
    private suspend fun deleteOne(
        conversation: Conversation,
        alsoOnOtherSide: Boolean,
        delete: suspend () -> DeleteConversationUseCase.Result = { deleteConversation(conversation.id, forEveryone = alsoOnOtherSide) },
    ): DeleteOutcome = try {
        when (val result = delete()) {
            is DeleteConversationUseCase.Result.Success -> {
                Logger.d(TAG, "Conversation deleted")
                DeleteOutcome.DONE
            }
            is DeleteConversationUseCase.Result.Asked -> {
                Logger.d(TAG, "Conversation deleted, the other side asked")
                globalModalManager.showDeleteAsked(result.name)
                DeleteOutcome.DONE
            }
            is DeleteConversationUseCase.Result.AdminOnMainDevice -> {
                tellFailed(R.string.group_leave_on_main)
                DeleteOutcome.TOLD
            }
            is DeleteConversationUseCase.Result.Unreachable -> {
                Logger.w(TAG, "A whistle's organisation could not be asked to erase its thread")
                DeleteOutcome.UNREACHABLE
            }
            is DeleteConversationUseCase.Result.Error -> {
                Logger.w(TAG, "Failed to delete a conversation: ${result.errorType}")
                DeleteOutcome.FAILED
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Failed to delete a conversation: ${e.javaClass.simpleName}")
        DeleteOutcome.FAILED
    }

    private fun askUnreachable(conversation: Conversation) {
        unreachable = conversation
        _state.update { it.copy(unreachableName = conversation.displayName) }
    }

    /** Closes one whistle; false when it failed. */
    private suspend fun closeOne(conversation: Conversation): Boolean = try {
        when (closeWhistle(conversation.id)) {
            is Result.Success -> {
                Logger.d(TAG, "Whistle closed")
                true
            }
            is Result.Error -> {
                Logger.w(TAG, "Failed to close a whistle")
                false
            }
            Result.Loading -> true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Failed to close a whistle: ${e.javaClass.simpleName}")
        false
    }

    private companion object {
        const val TAG = "ConversationSelection"
    }
}
