package com.nyx.nyxchat.domain.qr

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Renders [content] as a square QR image off the main thread. The content is never logged. */
class RenderQrCodeUseCase @Inject constructor(
    private val renderer: QrCodeRenderer,
) {
    suspend operator fun invoke(content: String, sizePixels: Int): QrMatrix = withContext(Dispatchers.Default) { renderer.render(content, sizePixels) }
}
