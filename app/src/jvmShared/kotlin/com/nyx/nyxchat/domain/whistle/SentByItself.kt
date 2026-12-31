package com.nyx.nyxchat.domain.whistle

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks work the person is not doing now, such as sending a message whose scheduled time has come. At Maximum what such
 * work queues on a chat's own link waits its turn, as anything queued does.
 */
class SentByItself : AbstractCoroutineContextElement(SentByItself) {
    companion object : CoroutineContext.Key<SentByItself>
}
