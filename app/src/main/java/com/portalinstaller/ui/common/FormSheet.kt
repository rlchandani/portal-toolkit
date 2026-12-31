/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Less room than this (a phone on its side with the keyboard open) belongs to the field being typed in. */
private val ROOM_FOR_FIXED_BUTTONS = 200.dp

/**
 * A bottom sheet with a form. It opens fully (half-way, the buttons lay below the edge), and its [buttons] stay in view under
 * the scrolling [content], whatever the phone's size, text size or keyboard. Swiping down closes it.
 * [scrolls] false: the content brings its own list, with `Modifier.weight(1f, fill = false)`. Its height is always limited.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FormSheet(onDismiss: () -> Unit, buttons: @Composable RowScope.() -> Unit, scrolls: Boolean = true, spacing: Dp = 12.dp,
                       content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        FormSheetBody(buttons, Modifier.belowStatusBar().imePadding(), scrolls, spacing, content)
    }
}

/** The inside of a [FormSheet]; on its own so that tests can give it any size. */
@Composable
internal fun FormSheetBody(buttons: @Composable RowScope.() -> Unit, modifier: Modifier = Modifier, scrolls: Boolean = true,
                           spacing: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val tight = maxHeight < ROOM_FOR_FIXED_BUTTONS
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth()) {
            // The content keeps its place in both cases, so the field keeps the focus when the keyboard makes it tight.
            Column(Modifier.weight(1f, fill = false).then(if (scrolls || tight) Modifier.verticalScroll(scroll) else Modifier)
                .fillMaxWidth().padding(horizontal = 16.dp)) {
                // A lazy list throws when a scrolling parent gives it endless height, so content with a list gets a limit there.
                Column(Modifier.then(if (tight && !scrolls) Modifier.heightIn(max = ROOM_FOR_FIXED_BUTTONS) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(spacing), content = content)
                if (tight) ButtonRow(Modifier, buttons)
            }
            if (!tight) ButtonRow(Modifier.padding(horizontal = 16.dp), buttons)
        }
    }
}

@Composable
private fun ButtonRow(modifier: Modifier, buttons: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, content = buttons)

/** A full-height sheet ends below the status bar: under it, its handle could not be pulled down. */
@Composable
private fun Modifier.belowStatusBar(): Modifier {
    val statusBar = WindowInsets.statusBars
    return layout { measurable, constraints ->
        val room = if (!constraints.hasBoundedHeight) constraints
            else constraints.copy(maxHeight = (constraints.maxHeight - statusBar.getTop(this)).coerceAtLeast(constraints.minHeight))
        val placeable = measurable.measure(room)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }
}
