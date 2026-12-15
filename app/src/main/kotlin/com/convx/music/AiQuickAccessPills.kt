package com.convx.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Two independent shortcuts, stacked on the left above the floating navigation bar. */
@Composable
internal fun AiQuickAccessPills(
    onAssistantClick: () -> Unit,
    onDjClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        QuickAccessPill(
            glyph = "✧",
            description = "Asistente",
            onClick = onAssistantClick,
        )
        QuickAccessPill(
            glyph = "♫",
            description = "DJ autónomo",
            onClick = onDjClick,
        )
    }
}

@Composable
private fun QuickAccessPill(
    glyph: String,
    description: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 7.dp,
        modifier = Modifier.semantics { contentDescription = description },
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Box(
            modifier = Modifier.size(width = 48.dp, height = 44.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(glyph, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
