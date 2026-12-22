package com.nyx.nyxchat.data.navia

/**
 * Thrown by [NaviaManager]'s `IfOpen` operations ([NaviaManager.packRoutedIfOpen],
 * [NaviaManager.packDirectIfOpen], [NaviaManager.unpackIfOpen], [NaviaManager.getIfOpen],
 * [NaviaManager.insertIfOpen], [NaviaManager.updateIfOpen] and [NaviaManager.removeIfOpen]) when Navia is not open, or when
 * the call reaches an interface that [NaviaManager.close] has begun to destroy; a call already
 * inside Navia when it is destroyed finishes normally. Those operations never open Navia, so this
 * is how their caller learns that the store is closed, as it is behind the app lock. It carries no
 * ids, DIDs or message text.
 *
 * It deliberately does not extend [uniffi.navia_core.DidCommException], since a closed Navia says
 * nothing about the frame: the websocket decode stage catches it on its own, before it settles an
 * unpack failure (`FrameDecoder.settleUnpackFailure`), so a frame that finds Navia closed is
 * never counted or ACKed.
 */
class NaviaClosedException : IllegalStateException("Navia is closed")
