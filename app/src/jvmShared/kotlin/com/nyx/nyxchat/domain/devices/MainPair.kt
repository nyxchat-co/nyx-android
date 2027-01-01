package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.whistle.MailboxHold
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the link pair to the main device is a mailbox, which it is only where the devices were linked at Maximum. At Maximum a linked
 * device whose pair is none makes no mailbox and reports none: everything it said of one would go on the main connection.
 */
@Singleton
class MainPair @Inject constructor(private val devices: dagger.Lazy<DeviceBook>, private val mailboxes: dagger.Lazy<MailboxHold>) {
    suspend fun isMailbox(): Boolean = devices.get().ownDevices().any { it.main && mailboxes.get().isMailbox(it.linkOurDid) }
}
