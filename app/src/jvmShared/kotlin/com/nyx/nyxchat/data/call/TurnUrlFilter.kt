package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.model.IceServersGrant

/**
 * The TURN client's URL rule (`docs/protocols/calls.md`, "Mediator control plane"): only `turn:` and `turns:` URLs are used, and a
 * call with none left fails. No STUN URL ever reaches libwebrtc, so the device never asks a STUN
 * server for its public address.
 *
 * The transport applies it when it parses an `ice-servers` reply, and [RelayPeerConfig.from]
 * applies it again to every grant the media engine is handed.
 */
internal object TurnUrlFilter {
    private val SCHEMES = listOf("turns:", "turn:")

    /**
     * [url] with its scheme in lower case when the scheme is `turn:` or `turns:` (in any case)
     * and something follows it, and no character is whitespace or a control character; null for
     * every other URL.
     */
    fun acceptUrl(url: String): String? {
        if (url.any { it.isWhitespace() || it.isISOControl() }) return null
        val scheme = SCHEMES.firstOrNull { url.startsWith(it, ignoreCase = true) } ?: return null
        val rest = url.substring(scheme.length)
        return if (rest.isEmpty()) null else scheme + rest
    }

    /**
     * [grant] with only the accepted URLs of each server, without a server left with no URL or
     * without its username or credential. The result may hold no server at all.
     */
    fun filter(grant: IceServersGrant): IceServersGrant = grant.copy(
        servers = grant.servers.mapNotNull { server ->
            val urls = server.urls.mapNotNull(::acceptUrl)
            if (urls.isEmpty() || server.username.isEmpty() || server.credential.isEmpty()) null else server.copy(urls = urls)
        },
    )
}
