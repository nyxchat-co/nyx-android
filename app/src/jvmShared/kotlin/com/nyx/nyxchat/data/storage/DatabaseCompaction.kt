package com.nyx.nyxchat.data.storage

/** Gives the database file back the space that deleted rows left in it. */
fun interface DatabaseCompaction {
    suspend fun compact()

    companion object {
        /** A VACUUM rewrites the whole file, so it runs only when the free pages add up to this much. */
        const val VACUUM_MIN_FREE_BYTES = 512L * 1024
    }
}
