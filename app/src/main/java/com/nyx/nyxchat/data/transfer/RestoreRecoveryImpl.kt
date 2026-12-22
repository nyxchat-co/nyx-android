package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.data.backup.BackupImporter
import com.nyx.nyxchat.data.backup.RestoreMarker
import com.nyx.nyxchat.domain.backup.RestoreRecovery
import dagger.Lazy
import javax.inject.Inject

/** [RestoreRecovery] over the archive's importer and its `restore_pending` mark. */
internal class RestoreRecoveryImpl @Inject constructor(
    private val marker: RestoreMarker,
    // Lazy: the importer holds the database, which nothing may build before the PIN opens the gate.
    private val importer: Lazy<BackupImporter>,
) : RestoreRecovery {
    override fun isPending(): Boolean = marker.isPending()

    override suspend fun recover() = importer.get().recoverInterruptedRestore()
}
