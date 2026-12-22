package com.nyx.nyxchat.data.attachments.export

/** The plaintext copies handed to other apps: the PIN and a logout empty them. */
interface ExportSweeper {
    suspend fun empty()
}
