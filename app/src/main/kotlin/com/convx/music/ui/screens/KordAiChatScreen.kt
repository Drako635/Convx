package com.convx.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

@Composable
fun KordAiChatScreen(
    navController: NavController,
    viewModel: KordAiChatViewModel = koinViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size, state.isSending) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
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
            Text(
                text = "Hablá con Kord sobre música, descubrí artistas y contale qué te gusta.",
                style = AppTheme.typography.bodyMedium,
                color = AppTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { draft = "Recomendame música tranquila para escuchar de noche." }, modifier = Modifier.weight(1f)) {
                    Text("Algo tranquilo")
                }
                Button(onClick = { draft = "Quiero descubrir artistas nuevos parecidos a mis gustos." }, modifier = Modifier.weight(1f)) {
                    Text("Descubrir música")
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.messages.isEmpty()) {
                    item {
                        Text(
                            text = "¡Hola! Soy Kord AI. Contame qué música te gusta o qué tenés ganas de escuchar.",
                            modifier = Modifier.fillMaxWidth().background(AppTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp)).padding(14.dp),
                            style = AppTheme.typography.bodyMedium,
                        )
                    }
                }
                itemsIndexed(state.messages) { _, message ->
                    ChatBubble(message)
                }
                if (state.isSending) {
                    item {
                        Text(
                            text = "Kord está pensando…",
                            modifier = Modifier.fillMaxWidth().background(AppTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp)).padding(14.dp),
                            style = AppTheme.typography.bodyMedium,
                        )
                    }
                }
                state.status?.let { status ->
                    item {
                        Text(status, color = AppTheme.colorScheme.error, style = AppTheme.typography.bodySmall)
                    }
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
                    placeholder = { Text("Escribile a Kord…") },
                    enabled = !state.isSending,
                    maxLines = 4,
                )
                Button(
                    onClick = {
                        viewModel.send(draft)
                        draft = ""
                    },
                    enabled = draft.isNotBlank() && !state.isSending,
                ) {
                    Text("Enviar")
                }
            }
            if (state.messages.isNotEmpty()) {
                Button(onClick = viewModel::clearConversation, modifier = Modifier.fillMaxWidth()) {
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
                    if (isUser) AppTheme.colorScheme.primaryContainer else AppTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(18.dp),
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            color = if (isUser) AppTheme.colorScheme.onPrimaryContainer else AppTheme.colorScheme.onSurface,
            style = AppTheme.typography.bodyMedium,
        )
    }
}
