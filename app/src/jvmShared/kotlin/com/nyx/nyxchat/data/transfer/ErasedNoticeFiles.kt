package com.nyx.nyxchat.data.transfer

import com.nyx.nyxchat.domain.transfer.ErasedNoticeStore
import com.nyx.nyxchat.domain.transfer.WipeNotice
import java.io.File

/** An empty file per notice in [directory]. It holds nothing about the account, and it is written after the wipe, so the wipe never deletes it. */
open class ErasedNoticeFiles(private val directory: () -> File) : ErasedNoticeStore {

    override fun mark(notice: WipeNotice) {
        directory().mkdirs()
        file(notice).createNewFile()
    }

    override fun consume(): WipeNotice? = WipeNotice.entries.filter { file(it).delete() }.firstOrNull()

    private fun file(notice: WipeNotice) = File(
        directory(),
        when (notice) {
            WipeNotice.PhoneErased -> "phone_erased"
            WipeNotice.LinkUnfinished -> "link_unfinished"
            WipeNotice.LinkNoSpace -> "link_no_space"
        },
    )
}
