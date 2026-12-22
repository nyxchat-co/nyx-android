package com.nyx.nyxchat.data.navia

/**
 * Thrown by [NaviaManager.packRouted] and [NaviaManager.packRoutedIfOpen] when the recipient's DID
 * document names a mediator other than this build's own. The app has one socket, to its own
 * mediator, so a frame for another one is not sent: it would reach a mediator that does not host
 * the recipient, or none.
 *
 * The message names no endpoint and no DID: a peer's service endpoint and the DID that carries it
 * are the metadata this app keeps out of logs and crash reports.
 */
class ForeignMediatorException : IllegalStateException("The recipient names another mediator")
