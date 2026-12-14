package com.convx.music.ai

import android.content.Context
import androidx.media3.common.MediaItem
import com.convx.music.BuildConfig
import com.convx.music.account.KordAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/** Syncs a coalesced playback session to the authenticated user's private taste-learning history. */
object KordListeningEventSync {
    suspend fun sync(
        context: Context,
        mediaItem: MediaItem,
        eventId: String,
        durationMs: Long,
        listenedMs: Long,
        sessionEnded: Boolean,
    ) = withContext(Dispatchers.IO) {
        val session = runCatching {
            KordAuthRepository(context.applicationContext).sessionForSync()
        }.getOrNull() ?: return@withContext
        val (user, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || publishableKey.isBlank()) return@withContext

        val localScheme = mediaItem.localConfiguration?.uri?.scheme?.lowercase()
        val source = if (localScheme == "file" || localScheme == "content") "local" else "kord"
        val safeDuration = durationMs.takeIf { it > 0 && it < Int.MAX_VALUE }?.toInt()
        val safeListened = listenedMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val completed = sessionEnded && safeDuration != null && safeListened >= safeDuration * 0.8
        val skipped = sessionEnded && safeDuration != null && safeListened < safeDuration * 0.35
        val metadata = mediaItem.mediaMetadata
        val payload = JSONObject()
            .put("user_id", user.id)
            .put("track_key", mediaItem.mediaId)
            .put("title", metadata.title?.toString())
            .put("artist", metadata.artist?.toString())
            .put("album", metadata.albumTitle?.toString())
            .put("source", source)
            .put("duration_ms", safeDuration ?: JSONObject.NULL)
            .put("listened_ms", safeListened)
            .put("completed", completed)
            .put("skipped", skipped)
            .put("played_at", Instant.now().toString())
            .put("client_event_id", eventId)

        val connection = (URL("$baseUrl/rest/v1/listening_events?on_conflict=user_id,client_event_id").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Prefer", "resolution=merge-duplicates,return=minimal")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) connection.errorStream?.close()
        } catch (_: Exception) {
            // Cloud learning is best-effort; it must never interrupt local playback.
        } finally {
            connection.disconnect()
        }
    }
}
