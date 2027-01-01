package com.nyx.nyxchat.ui.modal

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavOptionsBuilder
import com.nyx.nyxchat.R
import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetPendingGroupInvitesUseCase
import com.nyx.nyxchat.domain.group.usecase.RejectGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.handler.InvitationPrompter
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.usecase.AcceptInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.DismissPendingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.ObservePendingInvitationsUseCase
import com.nyx.nyxchat.domain.model.IncomingGroupInvite
import com.nyx.nyxchat.domain.push.model.DistributorConsentRequest
import com.nyx.nyxchat.domain.push.usecase.ApproveDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.DeclineDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.ObserveDistributorConsentUseCase
import com.nyx.nyxchat.domain.whistle.MailboxUnavailableException
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.base.BaseViewModel
import com.nyx.nyxchat.ui.common.toBitmap
import com.nyx.nyxchat.ui.leaveNewContact
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Global modal manager for app-wide modal display
 * This follows Android best practice for global state management
 *
 * Also the UI side of [InvitationPrompter], so the domain's invitation handler can raise the
 * connection-active confirmation without importing this class. The accept modal is driven by the
 * stored invitations ([observePendingConnectionInvites]), not by the handler.
 *
 * MainNavigation builds it on every start destination, the login and welcome screens included,
 * before any PIN. Every use case reaches the encrypted database, whose construction derives its
 * key, so each one comes through [dagger.Lazy] and is resolved where it is used: the pending-invite
 * queries while a session is open ([observePendingGroupInvites], [observePendingConnectionInvites]),
 * the others on a user action.
 */
@Singleton
class GlobalModalManager @Inject constructor(
    private val acceptInvitationUseCase: dagger.Lazy<AcceptInvitationUseCase>,
    private val generateInviteQrCodeWithRetryUseCase: dagger.Lazy<GenerateInviteQrCodeWithRetryUseCase>,
    private val createGroupUseCase: dagger.Lazy<CreateGroupUseCase>,
    private val acceptGroupInviteUseCase: dagger.Lazy<AcceptGroupInviteUseCase>,
    private val rejectGroupInviteUseCase: dagger.Lazy<RejectGroupInviteUseCase>,
    private val getPendingGroupInvitesUseCase: dagger.Lazy<GetPendingGroupInvitesUseCase>,
    private val observeDistributorConsentUseCase: dagger.Lazy<ObserveDistributorConsentUseCase>,
    private val approveDistributorUseCase: dagger.Lazy<ApproveDistributorUseCase>,
    private val declineDistributorUseCase: dagger.Lazy<DeclineDistributorUseCase>,
    private val observePendingInvitationsUseCase: dagger.Lazy<ObservePendingInvitationsUseCase>,
    private val dismissPendingInvitationUseCase: dagger.Lazy<DismissPendingInvitationUseCase>,
    private val authenticationStateManager: AuthenticationStateManager,
    private val navigationHandler: NavigationHandler,
    @DefaultDispatcher private val bitmapDispatcher: CoroutineDispatcher,
) : BaseViewModel(),
    InvitationPrompter {

    companion object {
        private const val TAG = "GlobalModalManager"
    }

    private val _inviteModalState = MutableStateFlow(InviteModalState())
    val inviteModalState: StateFlow<InviteModalState> = _inviteModalState.asStateFlow()

    private val _acceptInvitationModalState = MutableStateFlow(AcceptInvitationModalState())
    val acceptInvitationModalState: StateFlow<AcceptInvitationModalState> = _acceptInvitationModalState.asStateFlow()

    private var verifyInPerson: (() -> Unit)? = null

    private val _contactExistsModalState = MutableStateFlow(ContactExistsModalState())
    val contactExistsModalState: StateFlow<ContactExistsModalState> = _contactExistsModalState.asStateFlow()

    private val _distributorConsentRequest = MutableStateFlow<DistributorConsentRequest?>(null)

    /** The UnifiedPush app the person is asked to allow, while a session is open and one is waiting. */
    val distributorConsentRequest: StateFlow<DistributorConsentRequest?> = _distributorConsentRequest.asStateFlow()

    private val _createGroupModalState = MutableStateFlow(CreateGroupModalState())
    val createGroupModalState: StateFlow<CreateGroupModalState> = _createGroupModalState.asStateFlow()

    private val _groupInviteModalState = MutableStateFlow(GroupInviteModalState())
    val groupInviteModalState: StateFlow<GroupInviteModalState> = _groupInviteModalState.asStateFlow()

    /**
     * One-shot confirmations, as string resource ids.
     *
     * An event stream rather than modal state: these are things that happened once, and a
     * `StateFlow` would replay the last one to every new collector — so rotating the screen after
     * accepting an invitation would announce the connection all over again. The host resolves the
     * resource, because only the composable knows the user's locale.
     */
    private val _transientMessages = MutableSharedFlow<Int>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val transientMessages: SharedFlow<Int> = _transientMessages.asSharedFlow()

    /** Announces [messageRes] once, as the confirmations above are: the QR scanner's "Invite sent" uses it. */
    fun showTransientMessage(@StringRes messageRes: Int) {
        _transientMessages.tryEmit(messageRes)
    }

    /**
     * The name of each contact, group or organisation just asked to erase its copy of a conversation
     * we deleted. An event stream for the same reason as [transientMessages]; it lives here because
     * the screen that deleted is gone by the time the host shows it.
     */
    private val _deleteAsked = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val deleteAsked: SharedFlow<String> = _deleteAsked.asSharedFlow()

    fun showDeleteAsked(name: String) {
        _deleteAsked.tryEmit(name)
    }

    /**
     * Connection invitations the user has already accepted or ignored in this process.
     *
     * The mediator redelivers, and an INVITE the user dismissed must not reappear the moment the
     * socket reconnects. The pending-connection record itself is deliberately left to expire on
     * its own TTL, so the same QR code can still be scanned again on purpose.
     *
     * Concurrent because it is written from the main thread (accept, ignore) and read from the
     * WebSocket scope, which is where an inbound INVITE asks for the modal.
     */
    private val handledConnectionInvites: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Guards the accept modal's state together with [queuedConnectionInvites]. Held briefly, never
     * across a suspension: an INVITE asks for the modal from the WebSocket scope while the user
     * accepts and ignores on the main thread.
     */
    private val acceptModalLock = Any()

    /**
     * Invitations that arrived while the accept modal showed another one, in arrival order. Each
     * is also a stored row until the user answers it, so this queue is only the order of the
     * prompts: one lost with the process comes back from the store at the next PIN. Guarded by
     * [acceptModalLock].
     */
    private val queuedConnectionInvites = ArrayDeque<ConnectionInvitation>()

    // Callback for QR scan invite completion: it returns once the invite was sent or failed
    private var qrScanInviteCallback: (suspend (String) -> Unit)? = null

    /**
     * Show invite connection modal with optional pre-filled name
     */
    fun showInviteModal(contactName: String = "") {
        _inviteModalState.update { currentState ->
            currentState.copy(
                isVisible = true,
                contactName = contactName,
                profileInitials = generateInitials(contactName),
                error = null,
                errorAttempts = null,
                isQrScanMode = false,
            )
        }
    }

    /**
     * Show invite modal for QR scan flow with callback.
     *
     * The callback sends the invite and returns when it is done, one way or the other: the modal
     * shows its progress until then ([generateInviteQrCode]), and the scanner shows the outcome.
     */
    fun showQrScanInviteModal(contactName: String = "", onInviteCallback: suspend (String) -> Unit) {
        qrScanInviteCallback = onInviteCallback
        _inviteModalState.update { currentState ->
            currentState.copy(
                isVisible = true,
                contactName = contactName,
                profileInitials = generateInitials(contactName),
                error = null,
                errorAttempts = null,
                isQrScanMode = true,
            )
        }
    }

    /**
     * Hide invite connection modal and reset state
     */
    fun hideInviteModal() {
        _inviteModalState.update {
            InviteModalState() // Reset to default state
        }
    }

    /**
     * Update contact name and regenerate initials
     */
    fun updateContactName(name: String) {
        _inviteModalState.update { currentState ->
            currentState.copy(
                contactName = name,
                profileInitials = generateInitials(name),
                error = null, // Clear any previous errors
                errorAttempts = null,
            )
        }
    }

    /**
     * Generate invite QR code with current contact name OR complete QR scan invite
     */
    fun generateInviteQrCode() {
        val currentState = _inviteModalState.value
        if (currentState.contactName.isBlank()) {
            _inviteModalState.update { it.copy(error = R.string.invite_error_contact_name_required) }
            return
        }

        // If this is QR scan mode, call the callback instead of generating QR. The modal stays up,
        // loading, until the invite has been sent or has failed: closing it at the tap would show
        // the camera again while the send is still running, with nobody to tell how it ended.
        if (currentState.isQrScanMode) {
            if (currentState.isLoading) return
            val callback = qrScanInviteCallback
            _inviteModalState.update { it.copy(isLoading = true, error = null, errorAttempts = null) }
            launchWithErrorHandling {
                try {
                    callback?.invoke(currentState.contactName)
                } finally {
                    // Whatever the send came to, even a throwable or a cancellation: never a modal stuck loading
                    hideInviteModal()
                    qrScanInviteCallback = null
                }
            }
            return
        }

        _inviteModalState.update { it.copy(isLoading = true, error = null, errorAttempts = null) }

        launchWithErrorHandling {
            when (val result = generateInviteQrCodeWithRetryUseCase.get()(currentState.contactName)) {
                is GenerateInviteQrCodeWithRetryUseCase.Result.Success -> {
                    _inviteModalState.update { state ->
                        state.copy(
                            isLoading = false,
                            qrCode = result.qrCode.toBitmap(bitmapDispatcher),
                            qrData = result.qrData,
                            error = null,
                        )
                    }
                }
                is GenerateInviteQrCodeWithRetryUseCase.Result.NeedsConnection -> {
                    _inviteModalState.update { state ->
                        state.copy(isLoading = false, error = R.string.error_needs_connection, errorAttempts = null)
                    }
                }
                GenerateInviteQrCodeWithRetryUseCase.Result.MainDeviceOnly -> {
                    _inviteModalState.update { state ->
                        state.copy(isLoading = false, error = R.string.maximum_from_main_device, errorAttempts = null)
                    }
                }
                is GenerateInviteQrCodeWithRetryUseCase.Result.Error -> {
                    // result.errorType names the failure for diagnostics; it is never shown.
                    Logger.w(TAG, "QR invite generation failed after ${result.attemptsUsed} attempts")
                    _inviteModalState.update { state ->
                        state.copy(
                            isLoading = false,
                            error = R.string.invite_error_qr_generation_failed,
                            errorAttempts = result.attemptsUsed,
                        )
                    }
                }
            }
        }
    }

    /**
     * Show accept invitation modal with invitation details.
     *
     * An invitation the user already accepted or ignored is dropped: the mediator redelivers, and
     * a dismissed INVITE that pops straight back up reads as the app ignoring the user.
     *
     * While the modal shows another invitation (an accept of it may be in flight), this one waits
     * in [queuedConnectionInvites] and shows once the modal closes. The one on screen is never
     * swapped out, so an accept's result always lands on the invitation it was for. An invitation
     * already on screen or queued is dropped.
     *
     * The handled check runs under [acceptModalLock]. An accept marks its invitation handled while
     * the modal still shows it, and closes the modal only after that, under the lock. A redelivery
     * checked outside the lock could pass the check before the mark, and reach the lock after the
     * modal closed, showing again the invitation just accepted.
     */
    fun showAcceptInvitationModal(invitation: ConnectionInvitation) {
        // Contact names and group/invite identifiers are relationship metadata; the modal
        // lifecycle is not worth logging them for.
        synchronized(acceptModalLock) {
            if (invitation.inviteId in handledConnectionInvites) {
                Logger.d(TAG, "Invitation already handled in this session - not prompting again")
                return
            }
            val shown = _acceptInvitationModalState.value.invitation
            if (shown != null) {
                if (shown.isSameInvitation(invitation) || queuedConnectionInvites.any { it.isSameInvitation(invitation) }) {
                    Logger.d(TAG, "Invitation already on screen or waiting - not prompting twice")
                } else {
                    queuedConnectionInvites.addLast(invitation)
                    Logger.d(TAG, "Another invitation is on screen - this one waits its turn")
                }
                return
            }
            _acceptInvitationModalState.value = acceptModalStateFor(invitation)
        }
    }

    /**
     * Hide the accept invitation modal and reset its state, then show the next queued invitation
     * that is still unanswered, if any.
     */
    fun hideAcceptInvitationModal() {
        synchronized(acceptModalLock) {
            var next = queuedConnectionInvites.removeFirstOrNull()
            // A queued one can be answered already: another scan of the same QR code, accepted.
            while (next != null && next.inviteId in handledConnectionInvites) {
                next = queuedConnectionInvites.removeFirstOrNull()
            }
            _acceptInvitationModalState.value = next?.let(::acceptModalStateFor) ?: AcceptInvitationModalState()
        }
    }

    /**
     * Accept the connection invitation.
     *
     * One accept at a time: a second tap while the first is in flight is ignored, so one
     * invitation cannot send two INVITE-ACCEPTs or create two conversations.
     *
     * The accept takes up to about 20 s of its own (the socket wait plus the mediator's
     * confirmation), and up to as long again when it first waits for an accept the invite outbox
     * is sending (`ResumeUnconfirmedInviteAcceptsUseCase`): the invite repository runs one
     * accept at a time. The modal cannot be dismissed meanwhile ([ignoreInvitation]) and keeps its
     * invitation ([showAcceptInvitationModal]), so the result is shown on the invitation it
     * belongs to. The result is still checked against the modal before it is applied.
     *
     * Whatever ends the accept, the modal is let go: an accept that ends without a result, on a
     * throwable the use case did not turn into one or on a cancellation, shows the generic error
     * ([releaseUnsettledAccept]). A modal left loading could never be dismissed.
     */
    fun acceptInvitation() {
        val invitation = synchronized(acceptModalLock) {
            val currentState = _acceptInvitationModalState.value
            val shown = currentState.invitation ?: return
            if (currentState.isLoading) return
            _acceptInvitationModalState.value = currentState.copy(isLoading = true, error = null)
            shown
        }

        launchWithErrorHandling {
            try {
                val result = acceptInvitationUseCase.get()(
                    AcceptInvitationRequest(
                        inviteId = invitation.inviteId,
                        senderDid = invitation.senderDid,
                        senderName = invitation.senderName,
                        receiverDid = invitation.receiverDid,
                    ),
                )

                if (result is AcceptInvitationUseCase.Result.Success) {
                    // Remembered before the modal closes: the same INVITE can still be in flight
                    // from the mediator, and it must not prompt again now that it is accepted.
                    handledConnectionInvites += invitation.inviteId
                }
                if (!isShowing(invitation)) {
                    Logger.w(TAG, "Accept finished after its invitation left the modal - result not shown")
                    return@launchWithErrorHandling
                }

                when (result) {
                    is AcceptInvitationUseCase.Result.Success -> {
                        hideAcceptInvitationModal()
                        _transientMessages.tryEmit(R.string.invite_accepted_confirmation)
                        // Straight into the conversation that now exists — the whole point of
                        // accepting is to talk to this person.
                        navigateUnlessLocked(Destinations.chatRoute(result.conversationId)) {
                            leaveNewContact()
                        }
                    }
                    is AcceptInvitationUseCase.Result.Rejected -> {
                        _acceptInvitationModalState.update { state ->
                            state.copy(isLoading = false, error = result.reason.toMessageRes())
                        }
                    }
                    is AcceptInvitationUseCase.Result.NeedsConnection -> {
                        _acceptInvitationModalState.update { state ->
                            state.copy(isLoading = false, error = R.string.error_needs_connection)
                        }
                    }
                    is AcceptInvitationUseCase.Result.Error -> {
                        // result.message is diagnostic text from the data layer; it is never shown.
                        _acceptInvitationModalState.update { state ->
                            state.copy(isLoading = false, error = R.string.invite_error_accept_failed)
                        }
                    }
                }
            } finally {
                // A no-op once a result settled the modal. Otherwise the accept ended on a
                // throwable the use case did not turn into a result (it catches Exception only,
                // and Navia runs over JNA) or on a cancellation; either still propagates as before.
                releaseUnsettledAccept(invitation)
            }
        }
    }

    /**
     * Lets go of a modal whose accept of [invitation] ended without a result: it stops loading and
     * shows the generic error, so the user can retry or dismiss. While it loads, Ignore is disabled
     * and a dismissal is refused ([ignoreInvitation]), so without this it would stay up for good.
     * Whether that accept went out is unknown; if it did, the invite outbox finishes it
     * (`ResumeUnconfirmedInviteAcceptsUseCase`).
     *
     * Does nothing to a modal a result already settled (no longer loading) or that has moved on
     * to another invitation: one accept runs at a time, so a loading modal on [invitation] is this
     * accept's.
     */
    private fun releaseUnsettledAccept(invitation: ConnectionInvitation) {
        synchronized(acceptModalLock) {
            val state = _acceptInvitationModalState.value
            if (!state.isLoading || state.invitation?.isSameInvitation(invitation) != true) return
            Logger.w(TAG, "Accept ended without a result - modal released")
            _acceptInvitationModalState.value = state.copy(isLoading = false, error = R.string.invite_error_accept_failed)
        }
    }

    /**
     * Ignore the connection invitation.
     *
     * Nothing goes back on the wire: replying would confirm to whoever sent the INVITE that this
     * pairwise DID is live. The stored invitation is removed and remembered in this process, so
     * a copy of the INVITE that reaches the handler again is not prompted a second time, and the
     * pending-connection record is left to expire on its own TTL so the same QR code can still be
     * scanned deliberately later.
     *
     * Does nothing while an accept is in flight: the accept may already have reached the scanner,
     * and its result belongs on this modal. After a failed accept the user can dismiss; an accept
     * that may have gone out is finished by the invite outbox whatever the modal does
     * (`ResumeUnconfirmedInviteAcceptsUseCase`): shortly after, while the socket stays up, or on
     * the next authenticated connect.
     */
    fun ignoreInvitation() {
        synchronized(acceptModalLock) {
            val state = _acceptInvitationModalState.value
            if (state.isLoading) {
                Logger.d(TAG, "Ignore while the accept is in flight - modal kept open")
                return
            }
            val ignored = state.invitation
            if (ignored != null && ignored.inviteId.isNotBlank()) {
                handledConnectionInvites += ignored.inviteId
                // Removed from the store, so the ignored invitation is not offered again after a
                // restart; the pending connection stays, so the QR code can still be scanned.
                launchWithErrorHandling { dismissPendingInvitationUseCase.get()(ignored) }
            }
            hideAcceptInvitationModal()
        }
    }

    private fun isShowing(invitation: ConnectionInvitation): Boolean = synchronized(acceptModalLock) {
        _acceptInvitationModalState.value.invitation?.isSameInvitation(invitation) == true
    }

    private fun acceptModalStateFor(invitation: ConnectionInvitation) = AcceptInvitationModalState(
        isVisible = true,
        invitation = invitation,
        profileInitials = generateInitials(invitation.senderName),
    )

    /**
     * Same INVITE: the same nonce from the same sender. Two scans of one QR code share the nonce
     * but come from two DIDs, and are two invitations.
     */
    private fun ConnectionInvitation.isSameInvitation(other: ConnectionInvitation): Boolean = inviteId == other.inviteId && senderDid == other.senderDid

    /**
     * Announce that a connection this device asked for has just gone live.
     *
     * The scanning side never sees the accept modal — the other party accepts on their own
     * device — so without this the pairing completes silently and the new chat simply appears.
     */
    fun notifyConnectionActivated() {
        _transientMessages.tryEmit(R.string.invite_connection_active)
    }

    override fun announceConnectionActive() = notifyConnectionActivated()

    /**
     * Says that the code just read is the contact [contactName]'s, whose chat [conversationId] exists. With
     * [verifyInPerson], which a camera scan gives, the modal also offers the person to say that they read the
     * code in person; the callback runs only on that tap.
     */
    fun showContactExistsModal(conversationId: String, contactName: String, verifyInPerson: (() -> Unit)? = null) {
        this.verifyInPerson = verifyInPerson
        _contactExistsModalState.value = ContactExistsModalState(isVisible = true, conversationId = conversationId, contactName = contactName, canVerify = verifyInPerson != null)
    }

    /** The person said they read the contact's code in person: the modal closes and the scanner's callback runs. */
    fun confirmVerifiedInPerson() {
        val verify = verifyInPerson
        hideContactExistsModal()
        verify?.invoke()
    }

    /**
     * Navigates when a finished accept or create comes back to an app that has locked meanwhile:
     * the login screen has replaced the stack, and a chat route opened over it would show a
     * conversation before the PIN.
     */
    private fun navigateUnlessLocked(route: String, builder: NavOptionsBuilder.() -> Unit) {
        if (!authenticationStateManager.isLocked.value) navigationHandler.navigate(route, builder)
    }

    /** Opens the chat the "already in your contacts" modal names, and hides the modal. */
    fun openExistingChat() {
        val conversationId = _contactExistsModalState.value.conversationId
        hideContactExistsModal()
        if (conversationId.isBlank()) return
        navigationHandler.navigate(Destinations.chatRoute(conversationId)) {
            leaveNewContact()
        }
    }

    fun hideContactExistsModal() {
        verifyInPerson = null
        _contactExistsModalState.value = ContactExistsModalState()
    }

    /**
     * Generate initials from contact name
     * Follows same pattern as your existing avatar logic
     */
    private fun generateInitials(name: String): String {
        if (name.isBlank()) return ""

        val trimmedName = name.trim()
        val words = trimmedName.split("\\s+".toRegex())

        return when {
            words.size >= 2 -> {
                // First letter of first two words
                "${words[0].first().uppercase()}${words[1].first().uppercase()}"
            }
            words.size == 1 && words[0].length >= 2 -> {
                // First two letters of single word
                words[0].take(2).uppercase()
            }
            words.size == 1 && words[0].length == 1 -> {
                // Single letter
                words[0].uppercase()
            }
            else -> ""
        }
    }

    // Create Group Modal

    /** Counts the times the modal was closed: a create that outlives its modal must not touch the next one. */
    private var createGroupModalsClosed = 0

    /**
     * Show create group modal, named [name] to start with. With [sameMembersAs] the new group starts with our contacts among
     * that group's members.
     */
    fun showCreateGroupModal(name: String = "", sameMembersAs: String? = null) {
        _createGroupModalState.update { currentState ->
            currentState.copy(
                isVisible = true,
                groupName = name,
                profileInitials = if (name.isBlank()) "" else generateInitials(name),
                error = null,
                sameMembersAs = sameMembersAs,
            )
        }
    }

    /**
     * Hide create group modal and reset state
     */
    fun hideCreateGroupModal() {
        createGroupModalsClosed++
        _createGroupModalState.update {
            CreateGroupModalState() // Reset to default state
        }
    }

    /**
     * Update group name and regenerate initials
     */
    fun updateGroupName(name: String) {
        _createGroupModalState.update { currentState ->
            currentState.copy(
                groupName = name,
                profileInitials = generateInitials(name),
                error = null, // Clear any previous errors
            )
        }
    }

    /** The photo picker returned [uri] for the new group. */
    fun updateGroupPicture(uri: String) {
        _createGroupModalState.update { it.copy(pictureUri = uri) }
    }

    /**
     * Create the group with the current name.
     *
     * A fresh group has exactly one member, so on success we go straight to the member picker
     * rather than into an empty chat. A call while a create is running does nothing, so the
     * keyboard's Done and the Create button together cannot create the group twice.
     *
     * @param members the contacts chosen in a window's dialog, which only a linked device has: see [CreateGroupUseCase]
     */
    fun createGroup(members: List<String> = emptyList()) {
        val currentState = _createGroupModalState.value
        if (currentState.isLoading) return
        if (currentState.groupName.isBlank()) {
            _createGroupModalState.update { it.copy(error = R.string.create_group_error_name_required) }
            return
        }

        _createGroupModalState.update { it.copy(isLoading = true, error = null) }
        val closedBefore = createGroupModalsClosed

        launchWithErrorHandling {
            try {
                val result = createGroupUseCase.get()(currentState.groupName, currentState.pictureUri, members)
                if (createGroupModalsClosed != closedBefore) return@launchWithErrorHandling
                result.fold(
                    onSuccess = { conversation ->
                        hideCreateGroupModal()
                        // Conversation id and protocol group id are the same value.
                        navigateUnlessLocked(Destinations.groupMembersRoute(conversation.id, currentState.sameMembersAs)) {
                            launchSingleTop = true
                        }
                    },
                    // A linked device asked the main device, and the group comes here by sync
                    onFailure = { error ->
                        if (error is GroupFailure.DoneOnMainDevice) return@fold hideCreateGroupModal()
                        // error.message is diagnostic text from the data layer; it is never shown or logged.
                        Logger.w(TAG, "Group creation failed: ${error.javaClass.simpleName}")
                        _createGroupModalState.update { state ->
                            state.copy(
                                isLoading = false,
                                error = failureText(error, R.string.create_group_error_failed),
                            )
                        }
                    },
                )
            } finally {
                // A no-op once a result settled the modal. Otherwise the use case ended on a
                // throwable it did not fold into a Result (a Navia failure over JNA, a database
                // error) or on a cancellation: the modal stops loading and says so, so it is
                // never stuck with its buttons off. The throwable still propagates to the banner.
                if (createGroupModalsClosed == closedBefore) releaseUnsettledCreateGroup()
            }
        }
    }

    private fun failureText(error: Throwable, generic: Int): Int = when (error) {
        is GroupFailure.SocketNotConnected -> R.string.error_needs_connection
        is GroupFailure.MainDeviceAway -> R.string.word_code_error_main_device
        is GroupFailure.MainDeviceOnly -> R.string.maximum_from_main_device
        is GroupFailure.DeviceClocksDiffer -> R.string.device_clocks_differ
        is MailboxUnavailableException -> R.string.error_needs_connection
        else -> generic
    }

    /**
     * Lets go of a create-group modal whose create ended without a result: it stops loading and
     * shows the generic error. A modal a result already settled is no longer loading, so it is not
     * touched.
     */
    private fun releaseUnsettledCreateGroup() {
        _createGroupModalState.update { state ->
            if (state.isLoading) state.copy(isLoading = false, error = R.string.create_group_error_failed) else state
        }
    }

    // Group Invite Modal

    /**
     * Invites the user has already acted on in this process.
     *
     * The pending-invite flow re-emits between "accept/reject returns" and "the row's status hits
     * the database", which would otherwise pop the same modal straight back up. An entry is the
     * row's id with the time its invite arrived: an ignored invite the inviter sends again keeps
     * its id but arrives anew, so it shows again.
     */
    private val handledInvites = mutableSetOf<Pair<String, Long>>()

    private fun markHandled(invite: IncomingGroupInvite?) {
        if (invite != null && invite.id.isNotBlank()) handledInvites += invite.id to invite.receivedAt
    }

    /**
     * Watches for incoming group invites and shows the first pending one.
     *
     * The query runs only while a session is open (setup completed and authenticated): it reads the
     * encrypted database, which is neither built nor keyed before the PIN, and an invite that
     * arrived earlier must not surface mid-onboarding. The session's close ends the query and the
     * next PIN starts another. A query that fails ends with an empty list for that session only.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observePendingGroupInvites() {
        viewModelScope.launch {
            authenticationStateManager.isAuthenticated
                .combine(authenticationStateManager.isSetupCompleted) { isAuthenticated, isSetupCompleted ->
                    isAuthenticated && isSetupCompleted
                }
                .distinctUntilChanged()
                .flatMapLatest { sessionOpen ->
                    if (!sessionOpen) {
                        flowOf(emptyList())
                    } else {
                        getPendingGroupInvitesUseCase.get()()
                            .catch { throwable ->
                                Logger.w(TAG, "Pending group invite stream failed: ${throwable.javaClass.simpleName}")
                                emit(emptyList())
                            }
                    }
                }
                .collect { invites ->
                    val next = invites.firstOrNull { it.id.isNotBlank() && (it.id to it.receivedAt) !in handledInvites }
                    val shown = _groupInviteModalState.value
                    // The invite shown was settled elsewhere. While its own accept runs, the sheet closes only when nothing else waits
                    if (shown.isVisible && shown.inviteId !in invites.map { it.id } && (next == null || !shown.isLoading)) hideGroupInviteModal()
                    if (next != null && !_groupInviteModalState.value.isVisible) showGroupInviteModal(next)
                }
        }
    }

    /**
     * Mirrors the push registrar's consent request while a session is open: the question belongs
     * after the PIN, and a request raised on the lock screen waits for the next one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeDistributorConsent() {
        viewModelScope.launch {
            authenticationStateManager.isAuthenticated
                .combine(authenticationStateManager.isSetupCompleted) { isAuthenticated, isSetupCompleted ->
                    isAuthenticated && isSetupCompleted
                }
                .distinctUntilChanged()
                .flatMapLatest { sessionOpen -> if (sessionOpen) observeDistributorConsentUseCase.get()() else flowOf(null) }
                .collect { _distributorConsentRequest.value = it }
        }
    }

    fun approveDistributor() {
        val request = _distributorConsentRequest.value ?: return
        viewModelScope.launch { approveDistributorUseCase.get()(request.packageName) }
    }

    fun declineDistributor() {
        val request = _distributorConsentRequest.value ?: return
        viewModelScope.launch { declineDistributorUseCase.get()(request.packageName) }
    }

    /**
     * Show group invite modal when receiving an invite.
     *
     * The avatar initials come from the group name — the modal is about the group being joined,
     * and the inviter is named in the copy.
     */
    fun showGroupInviteModal(invite: IncomingGroupInvite) {
        // Inviter names and group identifiers are relationship metadata; not worth logging.
        _groupInviteModalState.update { currentState ->
            currentState.copy(
                isVisible = true,
                invite = invite,
                inviteId = invite.id,
                profileInitials = generateInitials(invite.groupName),
                error = null,
            )
        }
    }

    /**
     * Hide group invite modal and reset state
     */
    fun hideGroupInviteModal() {
        _groupInviteModalState.update {
            GroupInviteModalState() // Reset to default state
        }
    }

    /**
     * Accept the group invite and open the group chat.
     *
     * The display name shared with the group is resolved inside the use case from the stored user
     * profile — the UI has no say in it.
     */
    fun acceptGroupInvite() {
        val currentState = _groupInviteModalState.value
        val inviteId = currentState.inviteId

        if (inviteId.isBlank()) {
            _groupInviteModalState.update { it.copy(error = R.string.group_invite_error_invalid) }
            return
        }

        _groupInviteModalState.update { it.copy(isLoading = true, error = null) }

        launchWithErrorHandling {
            try {
                val result = acceptGroupInviteUseCase.get()(inviteId)
                result.fold(
                    onSuccess = { groupConversationId ->
                        markHandled(currentState.invite)
                        hideGroupInviteModal()
                        navigateUnlessLocked(Destinations.chatRoute(groupConversationId)) {
                            launchSingleTop = true
                        }
                    },
                    onFailure = { error ->
                        if (error is GroupFailure.DoneOnMainDevice) {
                            markHandled(currentState.invite)
                            return@fold hideGroupInviteModal()
                        }
                        // error.message is diagnostic text from the data layer; it is never shown or logged.
                        Logger.w(TAG, "Group invite accept failed: ${error.javaClass.simpleName}")
                        _groupInviteModalState.update { state ->
                            state.copy(
                                isLoading = false,
                                error = failureText(error, R.string.group_invite_error_accept_failed),
                            )
                        }
                    },
                )
            } finally {
                // As in [createGroup]: a throwable outside the Result never leaves the modal loading
                releaseUnsettledGroupInviteAccept(inviteId)
            }
        }
    }

    /**
     * Lets go of a group-invite modal whose accept of [inviteId] ended without a result. One that a
     * result settled is no longer loading, and one that moved on to another invite is left alone.
     */
    private fun releaseUnsettledGroupInviteAccept(inviteId: String) {
        _groupInviteModalState.update { state ->
            if (state.isLoading && state.inviteId == inviteId) state.copy(isLoading = false, error = R.string.group_invite_error_accept_failed) else state
        }
    }

    /** Closes the invite modal for this run without answering it: the invite stays pending and returns at the next start. */
    fun dismissGroupInvite() {
        markHandled(_groupInviteModalState.value.invite)
        hideGroupInviteModal()
    }

    /**
     * Reject/ignore the group invite
     */
    fun rejectGroupInvite() {
        val currentState = _groupInviteModalState.value
        val inviteId = currentState.inviteId

        if (inviteId.isNotBlank()) {
            markHandled(currentState.invite)
            launchWithErrorHandling {
                rejectGroupInviteUseCase.get()(inviteId)
            }
        }
        hideGroupInviteModal()
    }

    /**
     * Watches the stored connection invitations and shows each one in the accept modal, one at a
     * time ([showAcceptInvitationModal] queues the rest and drops one already on screen or
     * answered in this process). The stored row is what makes the prompt survive a process death
     * or a lock: the handler only writes it, and this shows it once a session is open, until the
     * user accepts or ignores.
     *
     * Runs only while a session is open, like [observePendingGroupInvites], for the same reason.
     * A query that fails ends with an empty list for that session only.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observePendingConnectionInvites() {
        viewModelScope.launch {
            authenticationStateManager.isAuthenticated
                .combine(authenticationStateManager.isSetupCompleted) { isAuthenticated, isSetupCompleted ->
                    isAuthenticated && isSetupCompleted
                }
                .distinctUntilChanged()
                .flatMapLatest { sessionOpen ->
                    if (!sessionOpen) {
                        flowOf(emptyList())
                    } else {
                        observePendingInvitationsUseCase.get()()
                            .catch { throwable ->
                                Logger.w(TAG, "Pending invitation stream failed: ${throwable.javaClass.simpleName}")
                                emit(emptyList())
                            }
                    }
                }
                .collect { invitations -> invitations.forEach(::showAcceptInvitationModal) }
        }
    }

    init {
        // Declared last so every property above is initialised before the collector starts.
        observePendingGroupInvites()
        observePendingConnectionInvites()
        observeDistributorConsent()
    }
}

/**
 * Maps a rejection reason to the message shown in the accept-invitation modal.
 *
 * Lives in the UI layer on purpose: the domain decides *why* an invitation was refused, the UI
 * decides how to say it, and `stringResource` picks the locale.
 */
@StringRes
private fun InvitationRejectionReason.toMessageRes(): Int = when (this) {
    InvitationRejectionReason.UNKNOWN_NONCE,
    InvitationRejectionReason.DID_MISMATCH,
    InvitationRejectionReason.ANOTHER_SCAN_ACCEPTED,
    InvitationRejectionReason.CODE_DECLINED,
    InvitationRejectionReason.CODE_ANOTHER_REQUEST,
    InvitationRejectionReason.REQUESTER_GONE,
    -> R.string.invite_error_no_longer_valid
    InvitationRejectionReason.EXPIRED -> R.string.invite_error_expired
}
