package com.convx.music.ai

import android.content.Context
import com.convx.music.BuildConfig
import com.convx.music.account.KordAuthRepository
import com.convx.music.db.entities.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Mirrors Kord likes to the authenticated profile so recommendations learn from favorites. */
object KordSavedTrackSync {
    suspend fun sync(context: Context, song: Song, liked: Boolean) = withContext(Dispatchers.IO) {
        val session = runCatching {
            KordAuthRepository(context.applicationContext).sessionForSync()
        }.getOrNull() ?: return@withContext
        val (user, token) = session
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val publishableKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || publishableKey.isBlank()) return@withContext

        val trackKey = song.song.id
        val encodedTrackKey = URLEncoder.encode(trackKey, "UTF-8")
        val url = if (liked) {
            "$baseUrl/rest/v1/saved_tracks?on_conflict=user_id,track_key"
        } else {
            "$baseUrl/rest/v1/saved_tracks?user_id=eq.${user.id}&track_key=eq.$encodedTrackKey"
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = if (liked) "POST" else "DELETE"
            connectTimeout = 5000
            readTimeout = 8000
            doOutput = liked
            setRequestProperty("apikey", publishableKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (liked) {
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Prefer", "resolution=merge-duplicates,return=minimal")
            }
        }
        try {
            if (liked) {
                val payload = JSONObject()
                    .put("user_id", user.id)
                    .put("track_key", trackKey)
                    .put("title", song.song.title)
                    .put("artist", song.artists.joinToString(", ") { it.name })
                    .put("album", song.song.albumName ?: JSONObject.NULL)
                    .put("source", if (song.song.isLocal) "local" else "kord")
                    .put("artwork_url", song.song.thumbnailUrl ?: JSONObject.NULL)
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            if (code !in 200..299) connection.errorStream?.close()
        } catch (_: Exception) {
            // Cloud likes are best-effort and never block a local favorite action.
        } finally {
            connection.disconnect()
        }
    }
}
