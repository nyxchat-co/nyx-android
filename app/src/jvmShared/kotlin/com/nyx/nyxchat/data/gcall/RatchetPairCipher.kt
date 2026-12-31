package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.local.database.dao.GroupRingKeyDao
import com.nyx.nyxchat.data.ratchet.RatchetCryptoException
import com.nyx.nyxchat.data.ratchet.RatchetNoSessionException
import com.nyx.nyxchat.data.ratchet.RatchetService
import com.nyx.nyxchat.domain.gcall.GroupCallPairCipher
import javax.inject.Inject
import javax.inject.Singleton

/** The pair ratchet as the group call's key channel: the session that carries the pair's messages seals and opens the sender keys. */
@Singleton
class RatchetPairCipher @Inject constructor(private val ratchet: RatchetService, private val ringKeys: dagger.Lazy<GroupRingKeyDao>) : GroupCallPairCipher {

    override suspend fun seal(ourDid: String, peerDid: String, plaintext: ByteArray): ByteArray? = try {
        ratchet.encrypt(ourDid, peerDid, plaintext)
    } catch (e: RatchetNoSessionException) {
        null
    } catch (e: RatchetCryptoException) {
        null
    }

    override suspend fun open(ourDid: String, peerDid: String, ciphertext: ByteArray, accept: (ByteArray) -> Boolean): ByteArray? = ratchet.openLive(ourDid, peerDid, ciphertext, accept) {
        // With the session: the member is owed our ring key again, however long the pair is held or the app lives
        ringKeys.get().clearSent(it.peerDid)
    }

    override fun keepHeld() = ratchet.keepHeld()

    override suspend fun releaseHeld() = ratchet.releaseHeld()
}
