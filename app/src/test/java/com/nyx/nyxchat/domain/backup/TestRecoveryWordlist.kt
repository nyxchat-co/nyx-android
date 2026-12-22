package com.nyx.nyxchat.domain.backup

import java.io.File

/** The real BIP-39 list from the app's resources, for tests that need phrases. */
object TestRecoveryWordlist {
    val file: File = listOf(File("src/main/res/raw/bip39_english.txt"), File("app/src/main/res/raw/bip39_english.txt")).first { it.isFile }

    val wordlist = RecoveryWordlist(file.readLines())
}
