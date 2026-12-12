/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.convx.music.ui.component.backdrop.Backdrop
import dev.chrisbanes.haze.HazeState

/**
 * Kept as a no-op for source compatibility with existing screen layouts.
 * The app-wide top-edge blur and its readability scrim are intentionally disabled.
 */
@Composable
fun TopFadeBlur(
    hazeState: HazeState,
    pageColor: Color,
    modifier: Modifier = Modifier,
    scrimColor: Color = pageColor,
    heightOverride: Dp? = null,
    backdrop: Backdrop? = null,
    startFade: Dp = 0.dp,
) = Unit
