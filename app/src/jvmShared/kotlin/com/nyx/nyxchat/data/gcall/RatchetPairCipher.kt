package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.ratchet.RatchetCryptoException
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.data.ratchet.SessionReady
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton

/** The pair ratchet as the group call's key channel: the session that carries the pair's messages seals and opens the sender keys. */
@Singleton
class RatchetPairCipher @Inject constructor(private val ratchet: RatchetService) : GroupCallPairCipher {
    private val held = ConcurrentLinkedQueue<SessionReady>()

    override suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray): ByteArray? = try {
        ratchet.encrypt(ourDid, peerDid, plaintext)
    } catch (e: RatchetNoSessionException) {
        null
    } catch (e: RatchetCryptoException) {
        null
    }

    override suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray): ByteArray? = ratchet.openLive(ourDid, peerDid, ciphertext) { held.add(it) }

    override fun announceHeld() {
        while (true) ratchet.announce(held.poll() ?: return)
    }
}
