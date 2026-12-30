package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

private val KeyShape = RoundedCornerShape(6.dp)
private val HintStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 22.sp)
private val KeyStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 20.sp)

/**
 * The right side of the window while nothing is open there.
 *
 * @param hasChats false on an account with no chat yet, where there is nothing to choose
 * @param keys the names of the keys that open the search for a chat
 */
@Composable
fun NothingOpen(hasChats: Boolean, keys: List<String>, modifier: Modifier = Modifier) {
    val colors = NyxTheme.colors
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Image(painterResource(R.drawable.logo), contentDescription = null, colorFilter = ColorFilter.tint(colors.content), modifier = Modifier.size(72.dp))
            if (hasChats) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.desktop_choose_chat),
                        fontFamily = BricolageGrotesque,
                        fontWeight = FontWeight.Normal,
                        fontSize = 28.sp,
                        lineHeight = 34.sp,
                        letterSpacing = tracked((-1.4).sp),
                        color = colors.content,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.semantics { heading() },
                    )
                    KeyHint(keys)
                }
            }
        }
    }
}

@Composable
private fun KeyHint(keys: List<String>) {
    val colors = NyxTheme.colors
    val spoken = stringResource(R.string.desktop_choose_chat_hint, keys.joinToString(" "))
    val parts = stringResource(R.string.desktop_choose_chat_hint, KEYS_HERE).split(KEYS_HERE).map { it.trim() }
    FlowRow(
        modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (parts.first().isNotEmpty()) Text(parts.first(), style = HintStyle, color = colors.contentSecondary)
        keys.forEach { KeyCap(it) }
        if (parts.last().isNotEmpty()) Text(parts.last(), style = HintStyle, color = colors.contentSecondary)
    }
}

/** The name of a key, in its frame. */
@Composable
internal fun KeyCap(name: String, rimAlpha: Float = 0.3f) {
    val content = NyxTheme.colors.content
    Text(name, style = KeyStyle, color = content, modifier = Modifier.border(1.dp, content.copy(alpha = rimAlpha), KeyShape).padding(horizontal = 6.dp))
}

private const val KEYS_HERE = "\u0000"
