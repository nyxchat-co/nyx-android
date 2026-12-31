package com.nyx.nyxchat.domain.pay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import java.time.LocalDate
import kotlin.random.Random

/** The wallet as the database keeps it, in memory. */
class MemoryWallet : PayWallet {
    /** [link] is the one link that may show the token, [MAIN] or a mailbox, and null while none has. */
    private class Row(val id: Long, val epoch: String, val bytes: ByteArray, var spent: Boolean = false, var did: String? = null, var kind: MarkKind? = null, var link: String? = null)

    private val rows = mutableListOf<Row>()
    private val pendingByEpoch = mutableMapOf<String, PendingBatch>()
    private val funded = mutableSetOf<Triple<String, MarkKind, String>>()
    private val vias = mutableMapOf<Triple<String, MarkKind, String>, String>()
    private val catchUps = mutableMapOf<Pair<String, String>, Long>()
    private val parked = mutableSetOf<String>()
    private var nextId = 1L

    val fundedMarks: Set<Triple<String, MarkKind, String>> get() = funded
    fun spentCount(epoch: String) = rows.count { it.epoch == epoch && it.spent }
    fun freshCount(epoch: String) = rows.count { it.epoch == epoch && !it.spent }
    fun reservedFor(epoch: String) = rows.filter { it.epoch == epoch && !it.spent && it.did != null }.map { it.did }

    fun pendingEpochs() = pendingByEpoch.keys.toSet()

    fun give(epoch: String, count: Int) {
        repeat(count) { rows += Row(nextId++, epoch, byteArrayOf(epoch.hashCode().toByte(), nextId.toByte())) }
    }

    override suspend fun hasAnyTokens() = rows.isNotEmpty()
    override suspend fun tokenCount(epoch: String) = rows.count { it.epoch == epoch }
    override suspend fun reserve(epoch: String, kind: MarkKind, dids: List<String>, via: String?) = dids.mapNotNull { did ->
        val link = via ?: MAIN
        val fresh = rows.filter { it.epoch == epoch && !it.spent }
        fresh.firstOrNull { it.did == did && it.kind == kind && it.link == link }?.let { return@mapNotNull Reserved(it.id, did, it.bytes, retried = true) }
        val shown = fresh.firstOrNull { it.did == null && it.link == link }
        val row = shown ?: fresh.lastOrNull { it.did == null && it.link == null } ?: return@mapNotNull null
        row.did = did
        row.kind = kind
        row.link = link
        Reserved(row.id, did, row.bytes, retried = false, shown = shown != null)
    }
    override suspend fun settleFund(token: Long, did: String, kind: MarkKind, epoch: String, spent: Boolean, via: String?) {
        if (spent) spend(token) else keepFor(token, via.takeUnless { it == FundedMark.INVITE })
        funded += Triple(did, kind, epoch)
        if (via != null) vias[Triple(did, kind, epoch)] = via
    }
    override suspend fun spend(token: Long) {
        rows.first { it.id == token }.spent = true
    }
    override suspend fun keepFor(token: Long, via: String?) {
        release(token)
        rows.first { it.id == token }.link = via ?: MAIN
    }
    override suspend fun release(token: Long) {
        rows.first { it.id == token }.apply {
            did = null
            kind = null
            link = null
        }
    }
    override suspend fun pending(epoch: String) = pendingByEpoch[epoch]
    override suspend fun savePending(epoch: String, batch: PendingBatch, requestDigest: ByteArray) {
        pendingByEpoch[epoch] = batch
    }
    override suspend fun dropPending(epoch: String) {
        pendingByEpoch.remove(epoch)
    }
    override suspend fun settleIssue(epoch: String, tokens: List<ByteArray>) {
        tokens.forEach { rows += Row(nextId++, epoch, it) }
        pendingByEpoch.remove(epoch)
    }
    override suspend fun freeCount(epoch: String) = rows.count { it.epoch == epoch && !it.spent && it.link == null }
    override suspend fun countFor(epoch: String, via: String?) = rows.count { it.epoch == epoch && !it.spent && it.did == null && (it.link == null || it.link == (via ?: MAIN)) }
    override suspend fun takeFree(epoch: String, count: Int): List<ByteArray> {
        val taken = rows.filter { it.epoch == epoch && !it.spent && it.link == null }.takeLast(count)
        rows.removeAll(taken.toSet())
        return taken.map { it.bytes }
    }
    override suspend fun addTokens(epoch: String, tokens: List<ByteArray>) {
        tokens.filter { t -> rows.none { it.bytes.contentEquals(t) } }.forEach { rows += Row(nextId++, epoch, it) }
    }
    override suspend fun isFunded(did: String, kind: MarkKind, epoch: String) = Triple(did, kind, epoch) in funded
    override suspend fun recordFunded(did: String, kind: MarkKind, epoch: String) {
        funded += Triple(did, kind, epoch)
    }
    override suspend fun moveMarks(peer: String, oldOwn: String, via: String?) {
        funded.filter { it.first == peer }.forEach { if (via == null) vias.remove(it) else vias[it] = via }
        funded.removeAll { it.first == oldOwn }
    }
    override suspend fun catchUpAt(mailbox: String, epoch: String) = catchUps[mailbox to epoch]
    override suspend fun setCatchUpAt(mailbox: String, epoch: String, at: Long) {
        catchUps[mailbox to epoch] = at
    }
    override suspend fun keepInviteMark(did: String) {
        vias.entries.removeAll { (mark, via) -> mark.first == did && via == FundedMark.INVITE }
    }
    override suspend fun forgetMarks(dids: Collection<String>) {
        funded.removeAll { it.first in dids }
        parked.removeAll(dids.toSet())
    }
    override suspend fun forgetMarksVia(mailbox: String) {
        funded.removeAll { it.first == mailbox || vias[it] == mailbox }
        catchUps.keys.removeAll { it.first == mailbox }
        rows.filter { it.link == mailbox }.forEach { it.spent = true }
    }
    override suspend fun funded(epoch: String) = funded.filter { it.third == epoch }.map { FundedMark(it.first, it.second, vias[it]) }
    override suspend fun parkedChats(): Set<String> = parked
    override suspend fun setParked(did: String, parked: Boolean) {
        if (parked) this.parked += did else this.parked -= did
    }
    override suspend fun dropBefore(epoch: String) {
        rows.removeAll { it.epoch < epoch }
    }

    private companion object {
        const val MAIN = "main"
    }
}

class MemoryState(override var lapsed: Boolean = false) : PayStateStore {
    override var document: String? = null
    override var highestVersion: Long = 0

    val notBefores = mutableMapOf<String, Long>()

    override fun accept(json: String, version: Long) {
        document = json
        if (version > highestVersion) highestVersion = version
    }

    override fun notBefore(key: String): Long? = notBefores[key]

    override fun setNotBefore(key: String, at: Long) {
        notBefores[key] = at
    }

    val owners = mutableMapOf<String, String>()

    override fun pendingOwner(epoch: String): String? = owners[epoch]

    override fun setPendingOwner(epoch: String, owner: String) {
        owners[epoch] = owner
    }

    override fun clearPendingOwner(epoch: String) {
        owners.remove(epoch)
    }

    val givens = mutableMapOf<Pair<String, String>, Int>()

    override fun given(deviceId: String, epoch: String): Int = givens[deviceId to epoch] ?: 0

    override fun setGiven(deviceId: String, epoch: String, count: Int) {
        givens[deviceId to epoch] = count
    }

    /** What the mailbox rows hold: the due time per mailbox, keyed with its epoch. */
    val mailboxNotBefores = mutableMapOf<Pair<String, String>, Long>()

    override suspend fun mailboxNotBefore(mailbox: String, epoch: String): Long? = mailboxNotBefores[mailbox to epoch]

    override suspend fun setMailboxNotBefore(mailbox: String, epoch: String, at: Long) {
        mailboxNotBefores[mailbox to epoch] = at
    }

    override var lifetimeOwner: String? = null

    val usedUps = mutableSetOf<String>()

    override fun usedUp(epoch: String): Boolean = epoch in usedUps

    override fun setUsedUp(epoch: String, usedUp: Boolean) {
        if (usedUp) usedUps += epoch else usedUps -= epoch
    }

    val paidThroughs = mutableMapOf<String, LocalDate>()

    override fun paidThrough(kind: String): LocalDate? = paidThroughs[kind]

    override fun setPaidThrough(kind: String, date: LocalDate) {
        paidThroughs[kind] = date
    }
}

/**
 * The contract of navia's pay exports as `pay_verify_keys_document` documents it, over documents
 * written as `v=<version>;exp=<seconds>;epochs=<a,b>`: a version below `min_version` is a rollback,
 * an `exp` not after `now` is expired. Blinding returns a request that names the epoch and a counter.
 */
class ContractCrypto(private val batch: Int = 4) : PayCrypto {
    var blinds = 0
        private set
    val minVersionsSeen = mutableListOf<Long>()

    override fun verifyKeys(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long): VerifiedKeys {
        minVersionsSeen += minVersion
        val parts = json.split(';').associate { it.substringBefore('=') to it.substringAfter('=') }
        val version = parts.getValue("v").toLong()
        val expires = parts.getValue("exp").toLong()
        if (version < minVersion) throw PayCryptoException(PayCryptoException.ROLLBACK)
        if (expires <= nowSeconds) throw PayCryptoException(PayCryptoException.EXPIRED)
        return VerifiedKeys(json, version, batch, parts.getValue("epochs").split(',').toSet(), expires)
    }

    override fun blind(json: String, directoryKey: ByteArray, minVersion: Long, nowSeconds: Long, epoch: String, count: Int): BlindedBatch {
        verifyKeys(json, directoryKey, minVersion, nowSeconds)
        blinds++
        return BlindedBatch("request-$epoch-$blinds".toByteArray(), "state-$epoch-$blinds".toByteArray())
    }

    override fun finalize(state: ByteArray, response: ByteArray): List<ByteArray> = List(batch) { "token-${String(state)}-$it".toByteArray() }
}

object AnyDirectoryKey : PayDirectoryKeys {
    override fun keyFor(json: String) = ByteArray(32)
}

/** Serves the documents it is given, in order, and counts the fetches. */
class SequenceKeysSource(private vararg val documents: String) : PayKeysSource {
    var fetches = 0
        private set

    override suspend fun fetch(): String? = documents.getOrNull(fetches++)
}

/** Answers each post from [replies] in turn, the last one for every post after, and keeps what it was sent. */
class ScriptedIssuer(private vararg val replies: IssueReply) : IssueTransport {
    val requests = mutableListOf<ByteArray>()
    val credentials = mutableListOf<String>()

    override suspend fun post(credential: Credential, epoch: String, request: ByteArray): IssueReply {
        requests += request
        credentials += credential.kind
        return replies[minOf(requests.size - 1, replies.size - 1)]
    }
}

/** A mediator that answers every `fund` item with the word [word], unless [words] is given for the call. */
class ScriptedFunds(var epoch: String? = "2026-12", var word: String = "ok", val mailboxes: Set<String> = emptySet()) : FundTransport {
    val frames = mutableListOf<List<FundItem>>()
    val vias = mutableListOf<String?>()
    var reply: ((List<FundItem>) -> FundReply)? = null

    override fun sessionEpoch(via: String?) = epoch

    override suspend fun isMailbox(did: String) = did in mailboxes

    override suspend fun fund(items: List<FundItem>, via: String?): FundReply {
        vias += via
        frames += items
        return reply?.invoke(items) ?: FundReply.Results(items.map { word })
    }
}

class StaticEntitlement(private vararg val kinds: String) : EntitlementSource {
    override suspend fun credentials() = kinds.map { Credential(it, "value-$it") }
}

/** The sleeps an engine asks for, kept; [gate] holds each one until it opens, and [cutBy] ends it as a lost connection would. */
class Pauses(private val gate: CompletableDeferred<Unit>? = null, private val cutBy: CancellationException? = null, private val onPause: (Long) -> Unit = {}) {
    val taken = mutableListOf<Long>()
    val pause: suspend (Long) -> Unit = {
        taken += it
        onPause(it)
        gate?.await()
        cutBy?.let { cut -> throw cut }
    }
}

/** 2026-12-10, in the middle of an epoch, and 2026-12-26, inside the week before the next one. */
const val MID_DECEMBER = 1_796_904_000_000L
const val LATE_DECEMBER = 1_798_286_400_000L

fun keysDocument(version: Long, expiresSeconds: Long, vararg epochs: String) = "v=$version;exp=$expiresSeconds;epochs=${epochs.joinToString(",")}"

fun engineOf(
    wallet: PayWallet = MemoryWallet(),
    state: MemoryState = MemoryState(),
    crypto: ContractCrypto = ContractCrypto(),
    source: PayKeysSource = SequenceKeysSource(keysDocument(1, Long.MAX_VALUE / 2000, "2026-12", "2027-01")),
    issuer: IssueTransport = ScriptedIssuer(IssueReply.Signed(ByteArray(1))),
    funds: FundTransport = ScriptedFunds(),
    entitlements: Set<EntitlementSource> = setOf(StaticEntitlement("code")),
    parking: PayParking = PayParking(),
    now: Long = MID_DECEMBER,
    clock: () -> Long = { now },
    pauses: Pauses = Pauses(),
    devices: PayDevices = PayDevices.Alone,
    tokensChanged: () -> Unit = {},
    markInvites: () -> Unit = {},
    chats: ActiveChats = ActiveChats { emptyList() },
    background: CoroutineScope? = null,
): PayEngine {
    val keys = PayKeys(crypto, AnyDirectoryKey, source, state, clock)
    return PayEngine(wallet, keys, crypto, issuer, funds, entitlements, state, parking, clock, pauses.pause, Random(7), devices, tokensChanged, markInvites, chats, background)
}
