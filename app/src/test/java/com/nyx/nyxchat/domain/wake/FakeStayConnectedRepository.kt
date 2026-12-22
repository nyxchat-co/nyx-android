package com.nyx.nyxchat.domain.wake

import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository

/** [StayConnectedRepository] in memory; every [set] and [forget] is recorded. */
internal class FakeStayConnectedRepository : StayConnectedRepository {
    val calls = mutableListOf<Boolean>()
    var forgotten = 0
    val enabled: Boolean get() = calls.lastOrNull() ?: false

    override suspend fun set(enabled: Boolean) {
        calls += enabled
    }

    override suspend fun forget() {
        forgotten++
    }
}
