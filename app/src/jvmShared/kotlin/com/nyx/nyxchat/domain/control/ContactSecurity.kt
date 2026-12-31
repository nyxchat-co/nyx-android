package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.AvatarRef

/**
 * What the contact screen shows about the security of a direct chat: whether it is [verified] and,
 * for the Advanced section, the [digits] both devices show for the pair and the [link] to send.
 */
data class ContactSecurity(
    /** The name the user sees for the contact: the nickname when there is one. */
    val contactName: String,
    val verified: Boolean,
    /** The 60 digits of [ContactFingerprint.digits], the same on both devices. */
    val digits: String,
    /** The verification link of [VerifyLinkCodec], from this device to the contact. */
    val link: String,
    /** The name the user gave the contact on this phone, or null. */
    val nickname: String? = null,
    /** The name the contact chose for themselves. */
    val theirName: String = contactName,
    /** Whether our profile picture goes to this contact. */
    val showMyPicture: Boolean = true,
    /** The picture the contact is shown with: the user's own for them ([AvatarRef.local]), else the one they set; null when there is neither. */
    val picture: AvatarRef? = null,
) {
    /** [digits] as the twelve groups of five it is read in. */
    val digitGroups: List<String>
        get() = digits.chunked(DIGITS_PER_GROUP)

    // The digits and the link are derived from the DIDs, and the name is the contact's
    override fun toString(): String = "ContactSecurity(verified=$verified)"

    private companion object {
        const val DIGITS_PER_GROUP = 5
    }
}

/** The kept direct chat [conversationId] that a code's recognition tags named, with the contact's [contactName]. */
class KnownChat(val conversationId: String, val contactName: String) {
    // The name is the contact's
    override fun toString(): String = "KnownChat"
}

/** What a verification link says about the chats of this device. */
sealed interface LinkMatch {
    /** It is the contact's link for the chat [conversationId], with [contactName]. */
    data class Match(val conversationId: String, val contactName: String) : LinkMatch {
        // The name is the contact's
        override fun toString(): String = "Match"
    }

    /** It is a link this device made for a contact: the contact is the one to open it. */
    data object Own : LinkMatch

    /** It matches no active direct chat. */
    data object None : LinkMatch
}
