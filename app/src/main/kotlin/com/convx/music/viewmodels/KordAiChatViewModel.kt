package com.convx.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convx.music.BuildConfig
import com.convx.music.account.KordAuthRepository
import com.convx.music.ai.AiChatClient
import com.convx.music.db.MusicDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID

data class KordChatMessage(
    val role: String,
    val text: String,
    val id: String = UUID.randomUUID().toString(),
    val createdAt: String = Instant.now().toString(),
)

data class KordAiChatState(
    val messages: List<KordChatMessage> = emptyList(),
    val isSending: Boolean = false,
    val status: String? = null,
)

class KordAiChatViewModel(context: Context, database: MusicDatabase) : ViewModel() {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("kord_ai_chat", Context.MODE_PRIVATE)
    private val authRepository = KordAuthRepository(appContext)
    private val playbackActions = com.convx.music.ai.KordAiPlaybackActions(appContext, database)
    private val _state = MutableStateFlow(KordAiChatState(messages = restoreMessages()))
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { authRepository.restore() }
            syncCloudConversation()
        }
    }

    private fun restoreMessages(): List<KordChatMessage> = runCatching {
        val array = JSONArray(preferences.getString("messages", "[]"))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val role = item.optString("role")
            val text = item.optString("text")
            if (role !in setOf("user", "assistant") || text.isBlank()) return@mapNotNull null
            KordChatMessage(
                role = role,
                text = text,
                id = item.optString("id").takeIf(String::isNotBlank) ?: UUID.randomUUID().toString(),
                createdAt = item.optString("created_at").takeIf(String::isNotBlank) ?: Instant.now().toString(),
            )
        }.takeLast(100)
    }.getOrDefault(emptyList())

    private fun persist(messages: List<KordChatMessage>) {
        val array = JSONArray()
        messages.takeLast(100).forEach { message ->
            array.put(
                JSONObject()
                    .put("id", message.id)
                    .put("role", message.role)
                    .put("text", message.text)
                    .put("created_at", message.createdAt)
            )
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
            try {
                // Make sure a persisted Kord session is restored before any authenticated call.
                runCatching { authRepository.restore() }
                // Cloud history is best-effort: a temporary REST/network failure must never
                // leave the composer stuck in "thinking" or prevent the AI request.
                runCatching { syncCloudConversation() }

                val playbackReply = runCatching { playbackActions.execute(prompt) }.getOrNull()
                if (playbackReply != null) {
                    val completed = _state.value.messages + KordChatMessage("assistant", playbackReply)
                    persist(completed)
                    _state.value = KordAiChatState(messages = completed)
                    runCatching { pushCloudMessages(completed.takeLast(100)) }
                    return@launch
                }

                val transcript = _state.value.messages.takeLast(20).joinToString("\n") {
                    (if (it.role == "user") "Usuario" else "Kord") + ": " + it.text
                }
                val musicalMemory = runCatching { loadMusicalMemory() }
                    .getOrDefault("No se pudo consultar la memoria musical; respondé usando el contexto de esta conversación.")
                val systemPrompt = """
                    Sos Kord AI, el asistente musical integrado en Kord. Respondé siempre en español rioplatense,
                    con tono natural, claro y útil. Ayudá con música, artistas, géneros, estados de ánimo,
                    organización de biblioteca y uso de Kord. Usá el perfil musical provisto como memoria a largo
                    plazo: respetá gustos, evitá insistir con artistas rechazados y diferenciá preferencias fuertes
                    de señales débiles. Si no hay datos suficientes, decilo y seguí aprendiendo.
                    Las órdenes explícitas de reproducir, pausar, continuar y pasar canciones se ejecutan fuera
                    del chat antes de pedirte una respuesta. No afirmes que ejecutaste acciones que no se confirmaron.
                    No inventes datos de canciones ni disponibilidad.
                    Memoria musical del usuario:
                    $musicalMemory
                """.trimIndent()
                val providerLogs = mutableListOf<String>()
                val answer = AiChatClient.complete(
                    context = appContext,
                    systemPrompt = systemPrompt,
                    userPrompt = "Conversación reciente:\n$transcript\n\nRespondé al último mensaje del usuario.",
                    onLog = { line -> providerLogs += line },
                )
                val providerStatus = providerLogs.lastOrNull()
                if (answer.isNullOrBlank()) {
                    _state.value = _state.value.copy(
                        isSending = false,
                        status = providerStatus ?: "No se pudo obtener una respuesta. Revisá el proveedor de IA en Ajustes."
                    )
                } else {
                    val completed = _state.value.messages + KordChatMessage("assistant", answer.trim())
                    persist(completed)
                    _state.value = KordAiChatState(messages = completed)
                    runCatching { pushCloudMessages(completed.takeLast(100)) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    isSending = false,
                    status = "Kord AI tuvo un problema: ${error.message ?: "error inesperado"}. Podés volver a intentarlo."
                )
            } finally {
                if (_state.value.isSending) _state.value = _state.value.copy(isSending = false)
            }
        }
    }

    /**
     * Calls the authenticated Supabase Edge Function. Provider credentials never enter the APK;
     * the function tries Groq first and Gemini as a fallback.
     */
    private suspend fun completeWithSupabaseAi(
        systemPrompt: String,
        userPrompt: String,
    ): Pair<String?, String?> = withContext(Dispatchers.IO) {
        val session = runCatching { authRepository.sessionForSync() }.getOrNull()
            ?: return@withContext null to "Iniciá sesión en Kord para usar su IA."
        val (_, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || publishableKey.isBlank()) {
            return@withContext null to "Supabase no está configurado en esta compilación."
        }
        val connection = (URL("$baseUrl/functions/v1/kord-ai-chat").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 55000
            doOutput = true
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val body = JSONObject().put("system_prompt", systemPrompt).put("user_prompt", userPrompt)
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val message = runCatching { JSONObject(response).optString("error") }.getOrDefault("")
                return@withContext null to "La IA no respondió (HTTP $code${message.takeIf { it.isNotBlank() }?.let { ", $it" } ?: ""})."
            }
            val json = JSONObject(response)
            json.optString("text").takeIf { it.isNotBlank() } to
                json.optString("provider").takeIf { it.isNotBlank() }?.let { "Proveedor: $it" }
        } catch (error: Exception) {
            null to "No se pudo conectar con la IA de Kord: ${error.message ?: "error de red"}."
        } finally {
            connection.disconnect()
        }
    }
    private suspend fun syncCloudConversation() = withContext(Dispatchers.IO) {
        val session = runCatching { authRepository.sessionForSync() }.getOrNull() ?: return@withContext
        val (user, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || apiKey.isBlank()) return@withContext

        val connection = (URL("$baseUrl/rest/v1/ai_chat_messages?select=client_message_id,role,content,created_at&user_id=eq.${user.id}&order=created_at.asc&limit=100").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val cloud = try {
            val code = connection.responseCode
            if (code !in 200..299) return@withContext
            JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
        val merged = (_state.value.messages + (0 until cloud.length()).mapNotNull { index ->
            val row = cloud.optJSONObject(index) ?: return@mapNotNull null
            val role = row.optString("role")
            val text = row.optString("content")
            if (role !in setOf("user", "assistant") || text.isBlank()) return@mapNotNull null
            KordChatMessage(
                role = role,
                text = text,
                id = row.optString("client_message_id"),
                createdAt = row.optString("created_at").ifBlank { Instant.now().toString() },
            )
        }).distinctBy { it.id }.sortedBy { it.createdAt }.takeLast(100)
        persist(merged)
        _state.value = _state.value.copy(messages = merged)
        pushCloudMessages(merged)
    }

    private suspend fun pushCloudMessages(messages: List<KordChatMessage>) = withContext(Dispatchers.IO) {
        val session = runCatching { authRepository.sessionForSync() }.getOrNull() ?: return@withContext
        val (user, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || apiKey.isBlank() || messages.isEmpty()) return@withContext
        val rows = JSONArray()
        messages.forEach { message ->
            rows.put(
                JSONObject()
                    .put("user_id", user.id)
                    .put("client_message_id", message.id)
                    .put("role", message.role)
                    .put("content", message.text)
                    .put("created_at", message.createdAt)
            )
        }
        val connection = (URL("$baseUrl/rest/v1/ai_chat_messages?on_conflict=user_id,client_message_id").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Prefer", "resolution=ignore-duplicates,return=minimal")
        }
        try {
            connection.outputStream.use { it.write(rows.toString().toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) {
                connection.errorStream?.close()
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun loadMusicalMemory(): String = withContext(Dispatchers.IO) {
        val session = runCatching { authRepository.sessionForSync() }.getOrNull()
            ?: return@withContext "Sin sesión de Kord: usar solo el contexto de esta conversación."
        val (user, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || apiKey.isBlank()) return@withContext "Memoria en la nube no configurada."
        // Recalculate the user's taste profile from recent listening and likes before
        // constructing the assistant prompt, rather than relying on a stale snapshot.
        runCatching {
            val refresh = (URL("$baseUrl/functions/v1/kord-smart-profile").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                refresh.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                refresh.responseCode
            } finally {
                refresh.disconnect()
            }
        }
        val url = "$baseUrl/rest/v1/ai_profile_snapshots?select=taste_profile,top_artists,top_genres&user_id=eq.${user.id}&limit=1"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 12000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) return@withContext "No se pudo recuperar el perfil musical guardado."
            val rows = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            if (rows.length() == 0) return@withContext "Todavía no hay suficientes reproducciones para crear un perfil."
            val row = rows.optJSONObject(0) ?: return@withContext "Perfil musical vacío."
            JSONObject()
                .put("profile", row.optJSONObject("taste_profile") ?: JSONObject())
                .put("top_artists", row.optJSONArray("top_artists") ?: JSONArray())
                .put("top_genres", row.optJSONArray("top_genres") ?: JSONArray())
                .toString()
        } catch (_: Exception) {
            "No se pudo consultar la memoria musical en este momento."
        } finally {
            connection.disconnect()
        }
    }

    fun clearConversation() {
        preferences.edit().remove("messages").apply()
        _state.value = KordAiChatState()
        viewModelScope.launch(Dispatchers.IO) {
            val session = runCatching { authRepository.sessionForSync() }.getOrNull() ?: return@launch
            val (user, token) = session
            val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
            val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
            if (!baseUrl.startsWith("https://") || apiKey.isBlank()) return@launch
            val url = "$baseUrl/rest/v1/ai_chat_messages?user_id=eq.${user.id}"
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                connectTimeout = 10000
                readTimeout = 12000
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Prefer", "return=minimal")
            }
            try { connection.responseCode } finally { connection.disconnect() }
        }
    }
}
