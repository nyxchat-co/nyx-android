package com.nyx.nyxchat.desktop.storage

/** Keys of one repeated byte for files made without an OS store. */
class FixedKeys(var byte: Byte = 7) : SealKeys {
    override fun newFilesDeviceBound() = false

    override fun key(deviceBound: Boolean, create: Boolean) = ByteArray(32) { byte }
}
