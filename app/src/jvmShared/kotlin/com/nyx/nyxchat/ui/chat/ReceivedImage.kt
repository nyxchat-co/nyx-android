package com.nyx.nyxchat.ui.chat

/**
 * An image pasted into the composer or inserted by its keyboard, read out of the sender's grant
 * while that grant is live. The bytes belong to whoever takes this and stay out of any log.
 */
class ReceivedImage(val bytes: ByteArray, val mediaType: String?) {
    override fun toString(): String = "ReceivedImage(size=${bytes.size}, mediaType=$mediaType)"
}
