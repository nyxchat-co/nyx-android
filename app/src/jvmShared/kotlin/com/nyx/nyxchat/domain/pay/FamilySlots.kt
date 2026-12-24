package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** The codes the family's payer made, kept on this device so they can be shown again and so the issuer's set can be replaced whole. */
interface SlotCodeStore {
    suspend fun all(): List<String>

    suspend fun add(code: String)

    suspend fun remove(code: String)

    suspend fun clear()

    /**
     * The mark of the last set the issuer took from this phone, null before the first. It stays on the phone: a backup and a
     * transfer to another phone carry the codes without it.
     */
    var acceptedMark: String?
}

/** What the issuer answered to the replacement of the family's slots. */
enum class SlotsReply { OK, NOT_ENTITLED, REJECTED, UNREACHABLE }

fun interface SlotsTransport {
    /** `POST /v1/family/slots`: [hashes] (lowercase hex of the SHA-256 of each code) become the purchase's slots and no others. */
    suspend fun replace(purchase: Credential, hashes: List<String>): SlotsReply

    /** `POST /v1/family/slots/count`: how many slots of the purchase that still work are not in [hashes], null when the issuer did not say. */
    suspend fun others(purchase: Credential, hashes: List<String>): Int? = null
}

sealed interface SlotsResult {
    data class Done(val codes: List<String>) : SlotsResult {
        override fun toString(): String = "Done(codes=${codes.size})"
    }

    /** This account holds no family purchase. */
    data object NoFamilyPurchase : SlotsResult

    data object Full : SlotsResult

    /** The issuer may hold codes made on another phone or before a reinstall, and adding one cancels them: ask first. */
    data object Unconfirmed : SlotsResult

    /** The issuer holds codes of an earlier purchase that this set cannot replace; [FamilySlots.reset] removes them all. */
    data object Rejected : SlotsResult

    data object Failed : SlotsResult
}

/**
 * The slot codes of a family plan. Play has no family sharing for a third-party subscription, so the
 * payer's app makes up to [MAX_SLOTS] codes, tells the issuer their hashes and hands each code to a
 * member, who redeems it like an activation code. A code is only kept once the issuer has taken the set it is in.
 */
@Singleton
class FamilySlots @Inject constructor(
    private val codes: SlotCodeStore,
    private val transport: SlotsTransport,
    private val play: PlayStore,
    private val newCode: CodeSource,
) {
    /** Each change replaces the whole set, so the kept codes are read and changed by one at a time. */
    private val lock = Mutex()

    suspend fun list(): List<String> = codes.all()

    /** Whether a change here cancels no code but the ones it means to, as far as this phone can tell. */
    suspend fun knowsAll(): Boolean = knowsAll(codes.all())

    // The mark is for an issuer that does not answer: a phone the payer no longer uses still finds its own there
    private suspend fun knowsAll(held: List<String>): Boolean {
        withTimeoutOrNull(COUNT_WAIT_MS) { purchase()?.let { transport.others(it, held.distinct().map(::hashHex)) } }?.let { return it == 0 }
        return when (val mark = codes.acceptedMark) {
            null -> held.isEmpty() && play.boughtFirstFamily
            else -> mark == markOf(held)
        }
    }

    private suspend fun purchase(): Credential? = credentialsOf(play.holdings().orEmpty().filter { PlayProducts.FAMILY in it.products }).firstOrNull()

    /** Without [confirmed], an add that may cancel codes this phone does not know sends nothing and answers [SlotsResult.Unconfirmed]. */
    suspend fun add(confirmed: Boolean = false): SlotsResult = lock.withLock {
        val held = codes.all()
        if (held.size >= MAX_SLOTS) return SlotsResult.Full
        if (!confirmed && !knowsAll(held)) return SlotsResult.Unconfirmed
        val code = newCode.next()
        replace(held + code) { codes.add(code) }
    }

    suspend fun remove(code: String): SlotsResult = lock.withLock { replace(codes.all() - code) { codes.remove(code) } }

    /** Replaces the issuer's set with the empty one; the kept codes go only once it took that, and every member using one loses access. */
    suspend fun reset(): SlotsResult = lock.withLock { replace(emptyList()) { codes.clear() } }

    private suspend fun replace(next: List<String>, then: suspend () -> Unit): SlotsResult {
        val purchase = purchase() ?: return SlotsResult.NoFamilyPurchase
        return withContext(NonCancellable) {
            when (transport.replace(purchase, next.map(::hashHex))) {
                SlotsReply.OK -> {
                    then()
                    codes.acceptedMark = markOf(next)
                    SlotsResult.Done(codes.all())
                }
                SlotsReply.NOT_ENTITLED -> SlotsResult.NoFamilyPurchase
                SlotsReply.REJECTED -> SlotsResult.Rejected
                SlotsReply.UNREACHABLE -> SlotsResult.Failed
            }
        }
    }

    companion object {
        const val MAX_SLOTS = 4
        private const val COUNT_WAIT_MS = 20_000L

        /** Names a set of codes without naming a code. */
        private fun markOf(codes: List<String>): String = hashHex(codes.map(::hashHex).sorted().joinToString(","))

        fun hashHex(code: String): String = MessageDigest.getInstance("SHA-256").digest(code.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/** Makes the code a member will type. */
fun interface CodeSource {
    fun next(): String

    companion object {
        /** Sixteen random bytes as base64url without padding, 22 characters. */
        val Random = CodeSource {
            val bytes = ByteArray(16).also(SecureRandom()::nextBytes)
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
