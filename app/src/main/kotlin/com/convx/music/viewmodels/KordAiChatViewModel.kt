package com.convx.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convx.music.ai.AiChatClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class KordChatMessage(val role: String, val text: String)

data class KordAiChatState(
    val messages: List<KordChatMessage> = emptyList(),
    val isSending: Boolean = false,
    val status: String? = null,
)

class KordAiChatViewModel(context: Context) : ViewModel() {
    private val preferences = context.applicationContext.getSharedPreferences("kord_ai_chat", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(KordAiChatState(messages = restoreMessages()))
    val state = _state.asStateFlow()

    private fun restoreMessages(): List<KordChatMessage> = runCatching {
        val array = JSONArray(preferences.getString("messages", "[]"))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val role = item.optString("role")
            val text = item.optString("text")
            if (role in setOf("user", "assistant") && text.isNotBlank()) KordChatMessage(role, text) else null
        }.takeLast(100)
    }.getOrDefault(emptyList())

    private fun persist(messages: List<KordChatMessage>) {
        val array = JSONArray()
        messages.takeLast(100).forEach { message ->
            array.put(JSONObject().put("role", message.role).put("text", message.text))
        }
        preferences.edit().putString("messages", array.toString()).apply()
    }

    fun send(rawText: String) {
        val prompt = rawText.trim()
        if (prompt.isBlank() || _state.value.isSending) return
        val updated = _state.value.messages + KordChatMessage("user", prompt)
        _state.value = KordAiChatState(messages = updated, isSending = true)
        persist(updated)

        viewModelScope.launch {
            val transcript = updated.takeLast(16).joinToString("\n") {
                (if (it.role == "user") "Usuario" else "Kord") + ": " + it.text
            }
            val systemPrompt = """Sos Kord AI, el asistente musical integrado en Kord. Respondé siempre en español rioplatense, con tono natural, claro y útil. Ayudá con música, artistas, géneros, estados de ánimo, organización de biblioteca y uso de Kord. Recordá el contexto incluido en la conversación reciente. No inventes funciones ni afirmes que cambiaste la reproducción, listas o ajustes: por ahora solo podés conversar y orientar. Si una acción no está disponible, explicalo brevemente. No inventes datos de canciones ni disponibilidad de servicios."""
            var providerStatus: String? = null
            val answer = AiChatClient.complete(
                context = preferencesContext(),
                systemPrompt = systemPrompt,
                userPrompt = "Conversación reciente:\n$transcript\n\nRespondé al último mensaje del usuario.",
                onLog = { providerStatus = it },
            )
            if (answer.isNullOrBlank()) {
                _state.value = _state.value.copy(isSending = false, status = providerStatus ?: "No se pudo obtener una respuesta. Revisá el proveedor y la clave de IA en Ajustes → IA.")
            } else {
                val completed = _state.value.messages + KordChatMessage("assistant", answer.trim())
                persist(completed)
                _state.value = KordAiChatState(messages = completed)
            }
        }
    }

    // Keep the application context used by AiChatClient without retaining an Activity.
    private fun preferencesContext(): Context = appContext
    private val appContext = context.applicationContext

    fun clearConversation() {
        preferences.edit().remove("messages").apply()
        _state.value = KordAiChatState()
    }
}
