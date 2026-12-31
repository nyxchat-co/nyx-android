package com.nyx.nyxchat.domain.devices

/** What this build of the app may do with an account, apart from what the account allows. The phones may do all of it. */
interface PlatformCapabilities {

    /** A new account can be made here. Where it cannot, the device joins an account that exists. */
    val canCreateAccount: Boolean get() = true

    /** The device can hold the root keys of an account, as its main device does. Where it cannot, it only ever asks the main device. */
    val canMintRoots: Boolean get() = true

    /** The account can be written to a backup file or sent to a new phone. */
    val canExportAccount: Boolean get() = true

    /** The account can be deleted from here. */
    val canDeleteAccount: Boolean get() = true

    /** The window can be kept out of screenshots and recordings. */
    val canBlockCapture: Boolean get() = true

    /** The keyboard can be asked to learn nothing from what is typed. */
    val canHideKeyboardLearning: Boolean get() = true

    /** The presence check can ring, which the phone's alarm clock does and a computer's window cannot. */
    val canCheckPresence: Boolean get() = true

    /** A contact can be added here, by a code or a scan. */
    val canAddContacts: Boolean get() = true

    /** A whistle can be started here. */
    val canStartWhistles: Boolean get() = true

    /** A contact's security code can be marked as compared, or the mark cleared; the mark belongs to the device that holds the root keys. */
    val canVerifyContacts: Boolean get() = true

    /** The chat list is dragged by touch, which is how its filter row is pulled in. Where it is not, the row stays open. */
    val canPullDownFilters: Boolean get() = true

    /** What the app keeps on the device can be listed and cleared here. */
    val canManageStorage: Boolean get() = true

    /** An avatar draws a photo here, so a picture can be chosen for a contact. */
    val canDrawPhotos: Boolean get() = true

    companion object : PlatformCapabilities
}
