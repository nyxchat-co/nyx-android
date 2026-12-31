package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ChatSetupRow
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ChatSetups] of a linked device at Maximum. A chat works there once the list the main device signed for its root names our DID, and,
 * for a mailbox made here, once it may write ([NewMailboxWait]): as long as nothing is sealed from it, the line stays. Below Maximum and
 * on the main device no chat is read.
 */
@Singleton
class RoomChatSetups internal constructor(
    private val dao: DeviceDao,
    private val routes: MediatorRouteRepository,
    private val dispatcher: CoroutineDispatcher,
) : ChatSetups {

    @Inject
    constructor(dao: DeviceDao, routes: MediatorRouteRepository) : this(dao, routes, Dispatchers.Default)

    override fun observeNotReady(): Flow<Set<String>> = onLinkedAtMaximum(emptySet()) { notReady().map { it.keys.toSet() }.catch { report(it) } }.distinctUntilChanged().flowOn(dispatcher)

    /** A read that fails here leaves the composer closed: open, it would send from a chat that may not work yet. */
    override fun observe(conversationId: String): Flow<ChatSetup?> = onLinkedAtMaximum<ChatSetup?>(null) {
        notReady().map { it[conversationId] }.catch {
            report(it)
            if (!it.isLockRefusal()) emit(ChatSetup.NOT_SET_UP)
        }
    }.distinctUntilChanged().flowOn(dispatcher)

    /** [there] on a linked device at Maximum, and [elsewhere] everywhere else; the level is followed first, then the role. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onLinkedAtMaximum(elsewhere: T, there: () -> Flow<T>): Flow<T> = routes.privacyLevel.map { it == PrivacyLevel.MAXIMUM }.distinctUntilChanged().flatMapLatest { maximum ->
        if (!maximum) return@flatMapLatest flowOf(elsewhere)
        dao.observeIsLinked().endOnLock().distinctUntilChanged().flatMapLatest { linked -> if (linked) there() else flowOf(elsewhere) }
    }

    /** The chats that do not work here, by their id. */
    private fun notReady(): Flow<Map<String, ChatSetup>> = dao.observeChatSetups().endOnLock().map { rows ->
        rows.filter { it.wait != null || !listed(it) }.associate { it.conversationId to stateOf(it) }
    }

    /** An old chat this device has no DID in is one nothing is being done for. */
    private fun stateOf(row: ChatSetupRow): ChatSetup = if (row.did != null || row.isNew) ChatSetup.BEING_SET_UP else ChatSetup.NOT_SET_UP

    private fun listed(row: ChatSetupRow): Boolean = row.did != null && row.list != null && row.did in DeviceListBlob.devicesOf(row.list)

    private fun report(failure: Throwable) {
        // The type only: a Room error can quote the query and its arguments
        if (!failure.isLockRefusal()) Logger.w(TAG, "The set up chats could not be read (${failure.javaClass.simpleName})")
    }

    private companion object {
        const val TAG = "ChatSetups"
    }
}
