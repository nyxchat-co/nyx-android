package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/** A desktop window that has one thing to say and offers nothing else: the logo, the words and the buttons in a row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WindowStatement(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    actions: @Composable FlowRowScope.() -> Unit,
) {
    ScrollingScreenColumn(
        modifier = modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background)
            .padding(start = 24.dp, end = 24.dp, bottom = 72.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.logo), contentDescription = null, colorFilter = ColorFilter.tint(NyxTheme.colors.content), modifier = Modifier.size(72.dp))
        Column(Modifier.widthIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                style = MaterialTheme.typography.displayMedium.tracked(),
                color = NyxTheme.colors.content,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(text = text, style = StatementBody, color = NyxTheme.colors.contentSecondary, textAlign = TextAlign.Center)
            if (error != null) Text(text = error, style = StatementBody, color = NyxTheme.colors.errorText, textAlign = TextAlign.Center)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(10.dp), content = actions)
    }
}

private val StatementBody = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp)
