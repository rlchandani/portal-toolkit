/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow

private const val STEP = 0.94f
private const val LEAST = 0.6f

/** One word under an icon: it grows with the person's letters as far as it has room, and never breaks in the middle ("Hous-e"). */
@Composable
internal fun OneLineLabel(text: String, modifier: Modifier = Modifier) {
    val style = LocalTextStyle.current
    val fontScale = LocalDensity.current.fontScale
    var share by remember(text, fontScale) { mutableFloatStateOf(1f) }
    var fits by remember(text, fontScale) { mutableStateOf(false) }
    Text(text, modifier.drawWithContent { if (fits) drawContent() }, style = style.copy(fontSize = style.fontSize * share, letterSpacing = style.letterSpacing * share),
        maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
        onTextLayout = { if (it.didOverflowWidth && share > LEAST) share *= STEP else fits = true })
}
