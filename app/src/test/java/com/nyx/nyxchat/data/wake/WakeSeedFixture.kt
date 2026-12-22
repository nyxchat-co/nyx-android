package com.nyx.nyxchat.data.wake

/** The padding seed the tests of the wake store sync with. */
val TEST_PAD_SEED = ByteArray(32) { (it * 7 + 1).toByte() }

fun WakeTagStore.sync(keys: List<WakeKey>) = sync(keys, TEST_PAD_SEED)
