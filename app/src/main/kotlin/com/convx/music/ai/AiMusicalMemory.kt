package com.convx.music.ai

import android.content.Context
import com.convx.music.BuildConfig
import com.convx.music.account.KordAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Small, short-lived cache so radio ranking does not repeatedly fetch the same profile. */
object AiMusicalMemory {
    private const val PREFS = "kord_ai_musical_memory"
    private const val CACHE_KEY = "profile_json"
    private const val CACHE_TIME_KEY = "profile_cached_at"
    private const val CACHE_TTL_MS = 15 * 60 * 1000L

    suspend fun load(context: Context): String = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val preferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val session = runCatching { KordAuthRepository(appContext).sessionForSync() }.getOrNull()
            ?: return@withContext ""
        val (user, token) = session
        val cached = preferences.getString(CACHE_KEY, null)
        val cachedAt = preferences.getLong(CACHE_TIME_KEY, 0L)
        val cachedUserId = preferences.getString("profile_user_id", null)
        val safeCached = cached.takeIf { cachedUserId == user.id }.orEmpty()
        if (cachedUserId == user.id && !cached.isNullOrBlank() &&
            System.currentTimeMillis() - cachedAt < CACHE_TTL_MS
        ) {
            return@withContext cached
        }
        val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
        val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY
        if (!baseUrl.startsWith("https://") || apiKey.isBlank()) return@withContext safeCached

        // Refresh the taste profile from listening_events and likes before reading it.
        // The function verifies the user's JWT and writes only that user's own snapshot.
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

        val connection = (URL("$baseUrl/rest/v1/ai_profile_snapshots?select=taste_profile,top_artists,top_genres&user_id=eq.${user.id}&limit=1").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3500
            readTimeout = 4500
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) return@withContext safeCached
            val rows = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            val row = rows.optJSONObject(0) ?: return@withContext safeCached
            val profile = JSONObject()
                .put("profile", row.optJSONObject("taste_profile") ?: JSONObject())
                .put("top_artists", row.optJSONArray("top_artists") ?: JSONArray())
                .put("top_genres", row.optJSONArray("top_genres") ?: JSONArray())
                .toString()
            preferences.edit()
                .putString(CACHE_KEY, profile)
                .putString("profile_user_id", user.id)
                .putLong(CACHE_TIME_KEY, System.currentTimeMillis())
                .apply()
            profile
        } catch (_: Exception) {
            safeCached
        } finally {
            connection.disconnect()
        }
    }
}
