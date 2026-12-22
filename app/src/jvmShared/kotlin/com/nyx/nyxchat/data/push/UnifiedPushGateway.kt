package com.nyx.nyxchat.data.push

import kotlinx.coroutines.flow.Flow

/**
 * The UnifiedPush connector's static API as the push registrar uses it: a seam, so the transport's
 * state machine is tested against a fake without the connector. [ConnectorUnifiedPushGateway] is
 * the one implementation, and with [NyxUnifiedPushService] the only code in the app that names the
 * connector.
 *
 * Every call blocks on the connector's own database, so callers make them off the main thread. None
 * contacts a server: the connector talks to the distributor app by local IPC.
 */
interface UnifiedPushGateway {
    /** The packages of the distributor apps installed on this phone. */
    fun distributors(): List<String>

    /** The name the launcher shows for the installed distributor [packageName], or the package name when it has none. */
    fun label(packageName: String): String

    /** The SHA-256 of the signing certificate of the installed [packageName], hex, or null when it cannot be read. */
    fun certificate(packageName: String): String?

    /** Emits when the set of installed distributors changes while the app runs. Blocks on the package manager, so collect it off the main thread. */
    val distributorsChanged: Flow<Unit>

    /** The package of the distributor the connector holds as chosen, or null for none. */
    fun savedDistributor(): String?

    /**
     * Makes [packageName] the chosen distributor, after unregistering from the one chosen before.
     * True when that changed the choice, which also drops the endpoint the old one handed out.
     */
    fun select(packageName: String): Boolean

    /**
     * Asks the chosen distributor for an endpoint that only a sender holding the VAPID key [vapid]
     * (the mediator's, base64url) can use. The answer comes later, to [NyxUnifiedPushService].
     *
     * @throws IllegalStateException when no distributor is chosen
     */
    fun register(vapid: String)

    /** Unregisters from the chosen distributor and forgets it. Does nothing when none is chosen; never throws. */
    fun unregister()

    /** [unregister] for the duress erase, which leaves no log line: the same steps, and nothing is logged. */
    fun unregisterQuietly()
}
