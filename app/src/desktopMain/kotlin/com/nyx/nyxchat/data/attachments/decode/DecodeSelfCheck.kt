package com.nyx.nyxchat.data.attachments.decode

import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.io.File

/** Decodes one picture of our own through a decode child, as the installed app does, to show that the bundled runtime can start it. */
object DecodeSelfCheck {
    /** The tier the child ran in, and why the picture did not decode, or null when it did. */
    class Result(val tier: DecodeChildLauncher.Tier, val failure: String?)

    fun run(workDir: File): Result {
        val png = Surface.makeRasterN32Premul(SIDE, SIDE).use { surface ->
            surface.makeImageSnapshot().use { image -> image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes } }
        }
        val launcher = DecodeChildLauncher(workDir)
        val decoder = ChildImageDecoder(launcher::start, ChildImageDecoder.DECODE_TIMEOUT_MS)
        val failure = when (val outcome = runBlocking { decoder.decode(png, DecodeRequest(DecodeKind.IMAGE, ImageFormat.PNG, BOX, BOX)) }) {
            is PictureDecode.Pixels -> if (outcome.width == SIDE && outcome.height == SIDE) null else "decoded at ${outcome.width}x${outcome.height}"
            is PictureDecode.Failed -> outcome.failure.name
        }
        return Result(launcher.tier, failure)
    }

    private const val SIDE = 8
    private const val BOX = 64
}
