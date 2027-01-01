package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity

/**
 * Whether [device] may be told of our root [root] and have a DID listed under it. At Maximum a root on a mailbox is only for a device
 * whose pair to this one is a mailbox too: a DID of another, listed under it, is one the contact writes to beside the mailbox. A pair
 * not known to be a mailbox is none.
 */
internal suspend fun mayBeTold(device: OwnDeviceEntity, root: String, isMaximum: Boolean, isMailbox: suspend (String) -> Boolean): Boolean = device.main || !isMaximum || !isMailbox(root) || isMailbox(device.linkOurDid)
