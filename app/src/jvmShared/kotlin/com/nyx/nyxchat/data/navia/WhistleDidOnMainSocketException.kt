package com.nyx.nyxchat.data.navia

/**
 * Thrown by the main socket's pack functions of [NaviaManager] ([NaviaManager.packRouted],
 * [NaviaManager.packRoutedIfOpen], [NaviaManager.packDirect], [NaviaManager.packDirectIfOpen],
 * [NaviaManager.packSelfProbeIfOpen]) when the sender is a whistle account. A whistle account
 * speaks to the mediator's onion service only; one frame from it on the main socket would link it
 * to this device's own account for good. It is thrown before the ratchet seals anything, so the
 * refused message leaves no session state behind. The message names no DID.
 */
class WhistleDidOnMainSocketException : IllegalStateException("A whistle account does not speak on the main socket")
