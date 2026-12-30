package com.nyx.nyxchat.data.tor

import java.net.Authenticator
import java.net.PasswordAuthentication
import java.util.concurrent.ConcurrentHashMap

/**
 * The login of navia-tor's SOCKS5 ports. Every port wants the RFC 1929 username/password method
 * (username: the isolation key, password: the session's secret), and OkHttp dials a SOCKS proxy with
 * `java.net.Socket(Proxy)`, which ignores the client's socket factory and asks the process-wide
 * [Authenticator] for the login. This is that authenticator, built so that it answers only for a
 * port a [TorHttp] client holds:
 *
 *  - **Per port.** A port belongs to one isolation key for as long as it is open, so the entry of a
 *    port is the login of that key: two clients (two keys, two ports) never read each other's, and
 *    any number of them connect at once.
 *  - **Only for Tor.** It answers a SOCKS5 request for a registered port on the IPv4 loopback and
 *    nothing else: not an HTTP proxy or server login, not another host that happens to use the same
 *    port number, not a port nobody registered. Every other request gets null, as with no
 *    authenticator at all.
 *  - **Nothing kept.** An entry holds the port and the [TorPorts] that opened it, not the secret.
 *    The secret is read from the session ([TorPorts.socksLogin]) when a connection asks, so it is
 *    the one of the running session, it changes with a restart and an ended session gives none: the
 *    connection is then refused by the port. Nothing here logs it or writes it anywhere.
 *
 * [install] makes it the default authenticator; [TorHttp] does it before it hands out a client.
 */
internal object TorSocksCredentials : Authenticator() {
    private const val PROTOCOL = "SOCKS5"
    private const val LOOPBACK = "127.0.0.1"

    private class Entry(val ports: TorPorts, val port: TorPort)

    private val entries = ConcurrentHashMap<Int, Entry>()

    /** Makes this the process's authenticator; repeating it changes nothing. */
    fun install() = setDefault(this)

    /** From now on connections to [port] log in with the credentials [ports] gives for it. */
    fun register(ports: TorPorts, port: TorPort) {
        install()
        // Ports of ended sessions would only pile up
        entries.values.removeAll { !it.ports.isCurrent(it.port) }
        entries[port.number] = Entry(ports, port)
    }

    /**
     * Whether the login kept for [port]'s number is still the one of its key and session. The login is
     * looked up by number, and a closed port's number can be given to another key.
     */
    fun holds(port: TorPort): Boolean {
        val kept = entries[port.number]?.port ?: return false
        return kept.username == port.username && kept.generation == port.generation
    }

    /** Drops the port whose username is [username], when its key is closed. */
    fun forget(username: String) {
        entries.values.removeAll { it.port.username == username }
    }

    override fun getPasswordAuthentication(): PasswordAuthentication? {
        if (requestingProtocol != PROTOCOL || !isLoopback()) return null
        val entry = entries[requestingPort] ?: return null
        return try {
            entry.ports.socksLogin(entry.port)
        } catch (e: TorNotRunningException) {
            null
        } catch (e: TorEngineException) {
            null
        }
    }

    /** The proxy the JDK asks for: the IPv4 loopback literal [TorHttp] gives its clients. */
    private fun isLoopback(): Boolean {
        val site = requestingSite
        return if (site != null) site.address.contentEquals(byteArrayOf(127, 0, 0, 1)) else requestingHost == LOOPBACK
    }
}
