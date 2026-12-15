package com.convx.music.ui.screens

import android.Manifest
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.navigation.NavController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.androidx.compose.koinViewModel
import com.convx.music.viewmodels.KordAiChatViewModel
import com.convx.music.viewmodels.KordChatMessage
import com.convx.music.ui.ios.compat.AppTheme
import com.convx.music.ui.ios.compat.Button
import com.convx.music.ui.ios.compat.OutlinedTextField
import com.convx.music.ui.ios.compat.Text
import com.convx.music.ui.screens.settings.SettingsPage
import java.util.Locale

@Composable
fun KordAiChatScreen(
    navController: NavController,
    viewModel: KordAiChatViewModel = koinViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    var voiceStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var speakReplies by rememberSaveable { mutableStateOf(true) }

    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spokenText = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
        if (result.resultCode == android.app.Activity.RESULT_OK && !spokenText.isNullOrBlank()) {
            draft = spokenText
            voiceStatus = "Te entendí. Enviando a Kord…"
            viewModel.send(spokenText)
        } else {
            voiceStatus = "No se detectó ninguna frase. Podés intentarlo de nuevo."
        }
    }

    val startRecognition = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-AR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-AR")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Hablale a Kord")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching { speechLauncher.launch(intent) }
            .onFailure { voiceStatus = "No hay un servicio de reconocimiento de voz disponible en este dispositivo." }
    }

    val microphonePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecognition()
        else voiceStatus = "Necesitás permitir el micrófono para hablar con Kord."
    }

    var textToSpeechReady by remember { mutableStateOf(false) }
    val textToSpeech = remember(context) {
        TextToSpeech(context.applicationContext) { status ->
            textToSpeechReady = status == TextToSpeech.SUCCESS
        }
    }
    DisposableEffect(textToSpeech) {
        onDispose { textToSpeech.stop(); textToSpeech.shutdown() }
    }
    LaunchedEffect(textToSpeechReady, textToSpeech) {
        if (textToSpeechReady) {
            val argentina = Locale("es", "AR")
            textToSpeech.language = if (textToSpeech.isLanguageAvailable(argentina) >= TextToSpeech.LANG_AVAILABLE) argentina else Locale("es")
        }
    }
    val latestAssistant = state.messages.lastOrNull { it.role == "assistant" }
    var lastSpokenMessageId by remember {
        mutableStateOf(state.messages.lastOrNull { it.role == "assistant" }?.id)
    }
    LaunchedEffect(latestAssistant?.id, speakReplies) {
        val message = latestAssistant
        if (textToSpeechReady && speakReplies && message != null && message.id != lastSpokenMessageId) {
            textToSpeech.speak(message.text, TextToSpeech.QUEUE_FLUSH, null, message.id)
            lastSpokenMessageId = message.id
            voiceStatus = "Kord respondió por voz."
        }
    }

    SettingsPage(
        navController = navController,
        title = "Kord AI",
        pageColor = AppTheme.colorScheme.background,
        horizontalPadding = 16.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(listOf(Color(0xFF173B63), Color(0xFF42215F), Color(0xFF171D38))),
                        RoundedCornerShape(28.dp),
                    )
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("✦", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text("KORD AI  ·  ASISTENTE MUSICAL", color = Color.White.copy(alpha = 0.78f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Text("Tu música, en conversación.", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Descubrí canciones, pedí recomendaciones y controlá la reproducción con tu voz o escribiendo.",
                    color = Color.White.copy(alpha = 0.82f),
                    style = AppTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            startRecognition()
                        } else {
                            microphonePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !state.isSending,
                ) { Text("🎙 Hablar") }
                Button(
                    onClick = {
                        speakReplies = !speakReplies
                        if (!speakReplies) textToSpeech.stop()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text(if (speakReplies) "Voz activada" else "Activar voz") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { draft = "Recomendame música tranquila para escuchar de noche." }, modifier = Modifier.weight(1f)) {
                    Text("Algo tranquilo")
                }
                Button(onClick = { draft = "Quiero descubrir artistas nuevos parecidos a mis gustos." }, modifier = Modifier.weight(1f)) {
                    Text("Descubrir música")
                }
            }
            voiceStatus?.let { Text(it, color = AppTheme.colorScheme.onSurfaceVariant, style = AppTheme.typography.bodySmall) }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.messages.isEmpty()) {
                    Text(
                        text = "¡Hola! Soy Kord AI. Tocá «Hablar» y contame qué música te gusta o qué tenés ganas de escuchar.",
                        modifier = Modifier.fillMaxWidth().background(AppTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp)).padding(14.dp),
                        style = AppTheme.typography.bodyMedium,
                    )
                }
                state.messages.forEach { message -> ChatBubble(message) }
                if (state.isSending) {
                    Text(
                        text = "Kord está pensando…",
                        modifier = Modifier.fillMaxWidth().background(AppTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp)).padding(14.dp),
                        style = AppTheme.typography.bodyMedium,
                    )
                }
                state.status?.let { status ->
                    Text(status, color = AppTheme.colorScheme.error, style = AppTheme.typography.bodySmall)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Escribile o dictale a Kord…") },
                    enabled = !state.isSending,
                    maxLines = 4,
                )
                Button(
                    onClick = {
                        viewModel.send(draft)
                        draft = ""
                    },
                    enabled = draft.isNotBlank() && !state.isSending,
                ) { Text("Enviar") }
            }
            if (state.messages.isNotEmpty()) {
                Button(onClick = viewModel::clearConversation, modifier = Modifier.fillMaxWidth()) {
                    textToSpeech.stop()
                    Text("Borrar conversación")
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: KordChatMessage) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Text(
            text = message.text,
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .background(
                    if (isUser) AppTheme.colorScheme.primaryContainer else AppTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f),
                    RoundedCornerShape(
                        topStart = 20.dp,
                        topEnd = 20.dp,
                        bottomEnd = if (isUser) 6.dp else 20.dp,
                        bottomStart = if (isUser) 20.dp else 6.dp,
                    ),
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
            color = if (isUser) AppTheme.colorScheme.onPrimaryContainer else AppTheme.colorScheme.onSurface,
            style = AppTheme.typography.bodyMedium,
        )
    }
}
