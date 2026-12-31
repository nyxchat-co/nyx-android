package com.nyx.nyxchat.desktop.ports

import com.nyx.nyxchat.domain.devices.PlatformCapabilities
import javax.inject.Inject
import javax.inject.Singleton

/** The desktop joins an account a phone made: it makes no account, never holds a root key and takes nothing out of the account but history. */
@Singleton
class LinkedDesktopCapabilities @Inject constructor() : PlatformCapabilities {
    override val canCreateAccount = false
    override val canMintRoots = false
    override val canExportAccount = false
    override val canDeleteAccount = false
    override val canBlockCapture = false
    override val canHideKeyboardLearning = false
    override val canCheckPresence = false
    override val canAddContacts = false
    override val canStartWhistles = false
    override val canVerifyContacts = false
    override val canManageStorage = false
    override val canPullDownFilters = false
    override val canDrawPhotos = false
}
