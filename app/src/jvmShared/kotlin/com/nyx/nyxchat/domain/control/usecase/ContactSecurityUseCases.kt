package com.nyx.nyxchat.domain.control.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.ContactSecurity
import com.nyx.nyxchat.domain.control.LinkMatch
import com.nyx.nyxchat.domain.control.VerifiedVia
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import javax.inject.Inject

/** What the contact screen shows about the security of the direct chat [conversationId], or null for any other chat. */
class GetContactSecurityUseCase @Inject constructor(
    private val verification: ContactVerificationRepository,
) {
    suspend operator fun invoke(conversationId: String): ContactSecurity? = verification.securityOf(conversationId)
}

/**
 * The user gave the contact of [conversationId] a name of their own; a blank [name] clears it. The contact is not told. The write
 * runs in the application scope, so the sheet or the chat closing as it is asked for does not cut it off.
 */
class SetContactNicknameUseCase @Inject constructor(
    private val contacts: ContactRepository,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: SentSync = SentSync.None,
) {
    suspend operator fun invoke(conversationId: String, name: String) = scope.async {
        contacts.setNickname(conversationId, name)
        sync.conversationsChanged(listOf(conversationId))
    }.await()
}

/**
 * Gives the contact of [conversationId] a picture of the user's own from the photo at a URI, or takes it away. It stays on the
 * user's side: nothing is sent to the contact. The photo is read and stored in the application scope, so the sheet closing
 * does not cut it off.
 */
class SetContactPictureUseCase @Inject constructor(
    private val pictures: ProfilePictureRepository,
    private val contacts: ContactRepository,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: SentSync = SentSync.None,
) {
    enum class Result { SET, UNREADABLE }

    /** Sets the picture [uri] holds, or removes the user's when [uri] is null. */
    suspend operator fun invoke(conversationId: String, uri: String?): Result = scope.async {
        val jpeg = if (uri == null) null else pictures.makeFrom(uri) ?: return@async Result.UNREADABLE
        contacts.setPicture(conversationId, jpeg)
        sync.pictureChanged(conversationId)
        Result.SET
    }.await()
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
