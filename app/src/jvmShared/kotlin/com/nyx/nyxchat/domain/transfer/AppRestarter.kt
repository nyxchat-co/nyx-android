package com.nyx.nyxchat.domain.transfer

/** Starts the app afresh and ends the process, so nothing of an erased session lives on. */
fun interface AppRestarter {
    fun restart()
}
