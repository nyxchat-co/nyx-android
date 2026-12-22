package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import com.nyx.nyxchat.resources.AndroidResources
import com.nyx.nyxchat.resources.LocalResourceLocale
import org.xml.sax.InputSource

@Composable
fun stringResource(id: Int): String = AndroidResources.string(id, LocalResourceLocale.current)

@Composable
fun stringResource(id: Int, vararg formatArgs: Any): String {
    val locale = LocalResourceLocale.current
    return String.format(locale, AndroidResources.string(id, locale), *formatArgs)
}

@Composable
fun pluralStringResource(id: Int, count: Int): String = AndroidResources.plural(id, count, LocalResourceLocale.current)

@Composable
fun pluralStringResource(id: Int, count: Int, vararg formatArgs: Any): String {
    val locale = LocalResourceLocale.current
    return String.format(locale, AndroidResources.plural(id, count, locale), *formatArgs)
}

@Composable
fun painterResource(id: Int): Painter {
    val bytes = remember(id) { AndroidResources.open("drawable", id).use { it.readBytes() } }
    if (bytes[0] == '<'.code.toByte()) {
        val density = LocalDensity.current
        return rememberVectorPainter(remember(bytes, density) { loadXmlImageVector(InputSource(bytes.inputStream()), density) })
    }
    return remember(bytes) { BitmapPainter(bytes.inputStream().use(::loadImageBitmap)) }
}
