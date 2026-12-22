package com.nyx.nyxchat

import com.nyx.nyxchat.domain.model.PeerBundle

/** A well-formed bundle for tests that carry an `rk` without exercising the engine. */
val TEST_PEER_BUNDLE = PeerBundle(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(1184) { 3 }, 0)
