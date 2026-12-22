package com.nyx.nyxchat.di

import com.nyx.nyxchat.data.receipts.DeliveredReceiptBatcher
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.message.DeliveredReceiptQueue
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * The queue that batches and delays the `delivered` receipts (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"), and the
 * app lock that empties it: its owed receipts name sender DIDs, which a locked app keeps nowhere.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ReceiptModule {

    @Binds
    abstract fun bindDeliveredReceiptQueue(batcher: DeliveredReceiptBatcher): DeliveredReceiptQueue

    @Binds
    @IntoSet
    abstract fun bindDeliveredReceiptLockCleanup(batcher: DeliveredReceiptBatcher): AppLockCleanup
}
