package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.sync.SentSync
import javax.inject.Inject

/** What the contact screen shows about the security of the direct chat [conversationId], or null for any other chat. */
class GetContactSecurityUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(conversationId: String): ContactSecurity? = verification.securityOf(conversationId)
}

/** The user gave the contact of [conversationId] a name of their own; a blank [name] clears it. It stays on this phone. */
class SetContactNicknameUseCase @Inject constructor(
    private val contacts: ContactRepository,
    private val sync: SentSync = SentSync.None,
) {
    suspend operator fun invoke(conversationId: String, name: String) {
        contacts.setNickname(conversationId, name)
        sync.conversationsChanged(listOf(conversationId))
    }
}

/** The user compared the security code with the contact's and they match: the chat is verified, by [VerifiedVia.DIGITS]. */
class ConfirmDigitsMatchUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(conversationId: String): Boolean = verification.markVerified(conversationId, VerifiedVia.DIGITS)
}

/**
 * The verification link [text] an app opened from outside Nyx: which chat it names, if any. Text
 * that is not a verification link, and a link that names no chat of this device, are [LinkMatch.None].
 */
class ResolveVerifyLinkUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(text: String): LinkMatch {
        val link = VerifyLinkCodec.decode(text) ?: return LinkMatch.None
        return verification.resolveLink(link)
    }
}

/** The user confirmed the sheet of a verification link that named [conversationId]: it is verified, by [VerifiedVia.LINK]. */
class ConfirmVerifyLinkUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(conversationId: String): Boolean = verification.markVerified(conversationId, VerifiedVia.LINK)
}

/** The user cleared the verification of [conversationId]: it is not verified any more, and the contact is not told. */
class ClearContactVerificationUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(conversationId: String): Boolean = verification.clearVerification(conversationId)
}
