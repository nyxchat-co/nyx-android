package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.group.GroupFailure
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.SendGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.usecase.RequestWithCodeUseCase
import com.nyx.nyxchat.domain.invite.usecase.RequestWithQrUseCase
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the main device does for a linked device that asks it to make a root (protocol 7.7, `ask`): its own use cases,
 * unchanged. `take-code` runs the one-time code request without its screen ([RequestWithCodeUseCase]), or, when its `code` is the text of a contact's QR code or invite link, the scan without its modal ([RequestWithQrUseCase]).
 */
@Singleton
class AccountRootOps @Inject constructor(
    private val invites: InviteRepository,
    private val users: UserRepository,
    private val createGroupUseCase: CreateGroupUseCase,
    private val sendInviteUseCase: SendGroupInviteUseCase,
    private val acceptGroupUseCase: AcceptGroupInviteUseCase,
    private val messages: MessageRepository,
    private val requestWithCode: RequestWithCodeUseCase,
    private val requestWithQr: RequestWithQrUseCase,
    private val historyServer: HistoryServer,
    private val groups: GroupRepository,
    private val spacing: ChatSpacing,
    private val control: ControlOutboxRepository,
    private val mailboxes: dagger.Lazy<MailboxDids>,
) : RootOps {

    override suspend fun showCode(): String? {
        val name = users.getCurrentUser()?.displayName.orEmpty()
        return invites.generateInviteLink(name).getOrNull()
    }

    /** A contact's QR code or invite link starts a scan of it; anything else is read as a word code. */
    override suspend fun takeCode(code: String): RequestWithQrUseCase.Outcome {
        val name = users.getCurrentUser()?.displayName ?: return RequestWithQrUseCase.Outcome.Failed
        val text = code.trim()
        val qr = InviteLinkCodec.decode(text) ?: text.takeIf { it.startsWith("{") }
        if (qr != null) return requestWithQr(qr, name)
        return requestWithCode(code, name)?.let { RequestWithQrUseCase.Outcome.Sent(it) } ?: RequestWithQrUseCase.Outcome.Failed
    }

    override suspend fun createGroup(name: String, members: List<String>): String? {
        val group = createGroupUseCase(name).getOrNull() ?: return null
        inviteToGroup(group.id, members)
        return group.id
    }

    override suspend fun inviteToGroup(groupId: String, members: List<String>): Boolean {
        var all = true
        // Whom the picker does not list here is answered as a stranger, so a request finds out no hidden chat
        val chats = members.associateWith { member ->
            messages.findConversationByParticipantDid(member)?.takeIf { it.type == ConversationType.DIRECT && it.status == ConversationStatus.ACTIVE && !it.isHidden }
        }
        val listed = members.mapNotNull { member -> chats[member]?.let { member to it.name.orEmpty() } }
        // At Maximum the invites go a gap apart, so all of them are stored first: an app that closes meanwhile loses none
        if (spacing.isMaximum && listed.size > 1) sendInviteUseCase.queue(groupId, listed)
        spacing.inTurn(members, { member -> chats[member]?.participants?.firstOrNull { it.isCurrentUser }?.userId }) { member ->
            val failure = try {
                val chat = chats[member]
                if (chat == null) GroupFailure.NoDirectChat() else sendInviteUseCase(groupId, member, chat.name.orEmpty()).exceptionOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            // A member already, or an invite that went a moment ago: nothing is missing
            if (failure != null && failure !is GroupFailure.AlreadyMember && failure !is GroupFailure.ResendTooSoon) {
                Logger.w(TAG, "A group invite a linked device asked for was not sent: ${failure.javaClass.simpleName}")
                all = false
            }
        }
        return all
    }

    override suspend fun acceptGroup(inviteId: String, groupId: String?, inviterDid: String?): Boolean {
        if (groupId == null || inviterDid == null) return acceptGroupUseCase(inviteId).isSuccess
        val ours = groups.findIncomingInviteId(groupId, inviterDid)
        // Joined here with no invite of that member on this device: what was asked is done
        if (ours == null && groups.getOurGroupDid(groupId) != null) return true
        return acceptGroupUseCase(ours ?: inviteId).isSuccess
    }

    override suspend fun history(): String? = historyServer.open()

    override suspend fun announce(conversationId: String): List<String> = control.releaseDevicesOf(conversationId)

    override suspend fun staysOffMain(conversationId: String): Boolean {
        val ours = groups.getOurGroupDid(conversationId)
            ?: messages.getConversationById(conversationId)?.participants?.firstOrNull { it.isCurrentUser }?.userId
            ?: return false
        return mailboxes.get().isMailboxOrUnknown(ours)
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
