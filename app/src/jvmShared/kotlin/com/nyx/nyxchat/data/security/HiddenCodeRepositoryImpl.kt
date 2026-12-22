package com.nyx.nyxchat.data.security

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.HiddenCodeDao
import com.nyx.nyxchat.data.local.database.entity.HiddenCodeEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.domain.hidden.HiddenCodeTagger
import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * [HiddenCodeRepository] over the `hidden_code` row and the key vault's tag.
 *
 * [matches] reads the row, or a per-process random stand-in when none is stored, and always makes
 * one tag and compares it in constant time, so the work does not show whether a code is set, what
 * shape the query has or whether the guess budget is spent. Failures are counted in memory by tag
 * (the same wrong candidate again is one), and only for candidates that could be a code: a digit
 * string of the policy's length. The count and the budget end at the lock. Nothing here logs.
 */
@Singleton
class HiddenCodeRepositoryImpl @Inject constructor(
    private val hiddenCodeDao: HiddenCodeDao,
    private val conversationDao: ConversationDao,
    private val tagger: HiddenCodeTagger,
    private val transaction: DatabaseTransactionRunner,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : HiddenCodeRepository,
    AppLockCleanup {

    private val random = SecureRandom()

    /** What [matches] reads when no code is stored, so a missing row costs what a present one does. */
    private val standIn: HiddenCodeEntity = HiddenCodeEntity(salt = randomBytes(SALT_BYTES), tag = randomBytes(TAG_BYTES))

    /** The tags of the wrong code-shaped candidates since the last lock. */
    private val failures: MutableSet<List<Byte>> = Collections.synchronizedSet(HashSet())

    override suspend fun matches(candidate: String): Boolean = try {
        withContext(ioDispatcher) {
            val row = hiddenCodeDao.get() ?: standIn
            val code = candidate.toByteArray(Charsets.UTF_8)
            val computed = tagger.hiddenCodeTag(row.salt, code)
            code.fill(0)
            if (computed == null) {
                false
            } else {
                try {
                    val equal = MessageDigest.isEqual(computed, row.tag)
                    if (!equal && HiddenCodePolicy.isValid(candidate)) failures.add(computed.toList())
                    equal && failures.size < HiddenCodePolicy.MAX_FAILED_GUESSES
                } finally {
                    computed.fill(0)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    override suspend fun isSet(): Boolean = withContext(ioDispatcher) { hiddenCodeDao.get() != null }

    override suspend fun setCode(code: String, hide: List<String>) {
        require(HiddenCodePolicy.isValid(code)) { "Not a valid secret code" }
        withContext(ioDispatcher) {
            val salt = randomBytes(SALT_BYTES)
            val codeBytes = code.toByteArray(Charsets.UTF_8)
            val tag = try {
                tagger.hiddenCodeTag(salt, codeBytes)
            } finally {
                codeBytes.fill(0)
            }
            checkNotNull(tag) { "The keys are not held" }
            transaction {
                hiddenCodeDao.put(HiddenCodeEntity(salt = salt, tag = tag))
                if (hide.isNotEmpty()) conversationDao.setHidden(hide, true)
            }
            failures.clear()
        }
    }

    override suspend fun removeCode() {
        withContext(ioDispatcher) {
            transaction {
                hiddenCodeDao.clear()
                conversationDao.unhideAll()
            }
            failures.clear()
        }
    }

    // Before the first suspension
    override suspend fun onLocked() {
        failures.clear()
    }

    private fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    private companion object {
        const val SALT_BYTES = 16
        const val TAG_BYTES = 32
    }
}
