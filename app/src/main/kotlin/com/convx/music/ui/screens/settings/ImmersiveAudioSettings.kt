package com.convx.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.convx.music.constants.BitPerfectKey
import com.convx.music.constants.SpatialAudioIntensityKey
import com.convx.music.constants.SpatialAudioKey
import com.convx.music.constants.SpatialAudioModeKey
import com.convx.music.utils.rememberPreference

private data class ImmersiveProfile(val id: String, val title: String, val description: String)

private val immersiveProfiles = listOf(
    ImmersiveProfile("immersive", "Immersive", "Escena amplia y envolvente"),
    ImmersiveProfile("cinema", "Cinema", "Mayor amplitud y profundidad"),
    ImmersiveProfile("music", "Music", "Expansión equilibrada para música"),
    ImmersiveProfile("studio", "Studio", "Espacialidad sutil y precisa"),
)

@Composable
fun ImmersiveAudioSettings(navController: NavController) {
    val (enabled, setEnabled) = rememberPreference(SpatialAudioKey, false)
    val (intensity, setIntensity) = rememberPreference(SpatialAudioIntensityKey, 0.65f)
    val (mode, setMode) = rememberPreference(SpatialAudioModeKey, "immersive")
    val (bitPerfect) = rememberPreference(BitPerfectKey, false)

    SettingsPage(
        navController = navController,
        title = "Immersive Audio",
        horizontalPadding = 16.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF171D2B)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .size(150.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(Color(0xFF8ACBFF), Color(0xFF5368C8), Color(0xFF20283F))
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.foundation.Canvas(Modifier.size(124.dp)) {
                            val center = this.center
                            drawCircle(Color.White.copy(alpha = 0.12f), radius = size.minDimension * 0.48f, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
                            drawCircle(Color.White.copy(alpha = 0.22f), radius = size.minDimension * 0.34f, center = center, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()))
                            drawCircle(Color.White.copy(alpha = 0.8f), radius = size.minDimension * 0.08f, center = center)
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("KORD", color = Color.White.copy(alpha = 0.72f), style = MaterialTheme.typography.labelMedium)
                    Text("Spatial Sound", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Expansión estéreo y crossfeed en tiempo real",
                        color = Color.White.copy(alpha = 0.68f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(18.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Audio espacial", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (enabled && !bitPerfect) "Procesamiento activo" else if (bitPerfect && enabled) "En pausa por Bit Perfect" else "Desactivado",
                                color = Color.White.copy(alpha = 0.65f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = setEnabled,
                            enabled = !bitPerfect,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("PERFIL DE SONIDO", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                immersiveProfiles.forEach { profile ->
                    FilterChip(
                        selected = mode == profile.id,
                        onClick = { setMode(profile.id) },
                        label = {
                            Column {
                                Text(profile.title)
                                Text(profile.description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(18.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Intensidad", style = MaterialTheme.typography.titleMedium)
                        Text("${(intensity * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
                    }
                    Slider(
                        value = intensity.coerceIn(0f, 1f),
                        onValueChange = setIntensity,
                        enabled = enabled && !bitPerfect,
                    )
                    Text(
                        "Ajustá la amplitud espacial. Los cambios se aplican durante la reproducción.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                "Kord Immersive Audio utiliza procesamiento estéreo propio. No es una implementación ni una certificación Dolby Atmos. Bit Perfect lo omite para conservar la señal original.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
