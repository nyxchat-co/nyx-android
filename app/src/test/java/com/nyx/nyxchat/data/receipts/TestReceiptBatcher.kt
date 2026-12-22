package com.nyx.nyxchat.data.receipts

import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlin.random.Random

/**
 * The real [DeliveredReceiptBatcher] for a test that runs the handlers over the real repository, so
 * the frame the repository packs is the one production sends. On the default scope its holds sit on a
 * scheduler nobody advances: a receipt leaves only when the test calls `flushNow()`. Given the test's
 * own scope, the holds run in its virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun testReceiptBatcher(
    messages: MessageRepository,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher()),
): DeliveredReceiptBatcher = testReceiptBatcher(dagger.Lazy { messages }, scope)

/** The same for a repository that is built after the batcher it sends its frames behind. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun testReceiptBatcher(
    messages: dagger.Lazy<MessageRepository>,
    scope: CoroutineScope,
): DeliveredReceiptBatcher = DeliveredReceiptBatcher(
    messages = messages,
    visibility = ForegroundForever,
    scope = scope,
    random = Random(0),
)

/** An app that never leaves the foreground, so no flush comes from a stop. */
internal object ForegroundForever : AppVisibility {
    override fun isVisible(): Boolean = true

    override val starts: Flow<Unit> = emptyFlow()

    override val stops: Flow<Unit> = MutableSharedFlow()
}
