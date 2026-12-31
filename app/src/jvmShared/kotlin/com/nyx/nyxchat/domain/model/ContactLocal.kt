package com.nyx.nyxchat.domain.model

/**
 * What the user alone puts on a contact, and no one else is ever told: the name they gave them and the revision of the picture they
 * gave them. The two travel as one value, so whoever shows a contact's name by it has the picture to show as well.
 */
data class ContactLocal(val nickname: String? = null, val pictureRev: Long? = null) {
    // The user's word for a person
    override fun toString(): String = "ContactLocal"
}
