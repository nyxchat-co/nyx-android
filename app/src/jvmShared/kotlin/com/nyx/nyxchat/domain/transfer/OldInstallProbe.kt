package com.nyx.nyxchat.domain.transfer

/**
 * Tells whether this phone holds data no key vault can open: a database or a key from before the
 * vault. The vault is the only key source, so such data is unreadable and the install is treated
 * as a fresh one.
 */
fun interface OldInstallProbe {
    /**
     * True when a Room or Navia database file, or an Android Keystore entry of an old install, is
     * present. Touches the file system and the Keystore, so it runs off the main thread.
     */
    suspend fun hasOldData(): Boolean
}
