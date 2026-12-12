/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * Enables per-row edge blur only inside a scrolling screen's content subtree.
 * This deliberately avoids a fixed overlay that can blur unrelated UI.
 */
val LocalListEdgeBlurEnabled = staticCompositionLocalOf { false }

/**
 * Blurs this row progressively as it approaches and passes the top edge of
 * its own scrolling viewport. The row itself owns the effect, so fixed chrome,
 * headers and the player are never sampled or blurred.
 */
@Composable
fun Modifier.listEdgeBlur(): Modifier {
    if (!LocalListEdgeBlurEnabled.current) return this

    val density = LocalDensity.current
    val thresholdPx = with(density) { 116.dp.toPx() }
    val rampPx = with(density) { 76.dp.toPx() }
    var topInRoot by remember { mutableFloatStateOf(Float.NaN) }
    val blurRadius by remember {
        derivedStateOf {
            if (topInRoot.isNaN()) 0f
            else (((thresholdPx - topInRoot) / rampPx).coerceIn(0f, 1f) * 10f)
        }
    }

    return this
        .onGloballyPositioned { coordinates ->
            topInRoot = coordinates.positionInRoot().y
        }
        .blur(
            radius = blurRadius.dp,
            edgeTreatment = BlurredEdgeTreatment.Rectangle,
        )
}
