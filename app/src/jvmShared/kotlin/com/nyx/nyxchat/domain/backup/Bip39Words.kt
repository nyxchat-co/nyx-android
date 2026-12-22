package com.nyx.nyxchat.domain.backup

/** The 2048 words of the BIP-39 English list in the file's order, loaded once for the recovery phrase and the one-time word code. */
class Bip39Words(val list: List<String>) {
    init {
        require(list.size == SIZE) { "The list has $SIZE words" }
    }

    companion object {
        const val SIZE = 2048
    }
}
