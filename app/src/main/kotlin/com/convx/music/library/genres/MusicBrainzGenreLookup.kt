package com.convx.music.library.genres

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * MusicBrainz fallback for tracks that have no embedded/audio-derived genre.
 * Requests are serialized and spaced at least one second apart per MusicBrainz policy.
 */
object MusicBrainzGenreLookup {
    private const val USER_AGENT = "Convx/1.0 (https://github.com/Drako635/Convx)"
    private val requestMutex = Mutex()
    private val cache = ConcurrentHashMap<String, List<String>>()
    private var lastRequestAt = 0L

    suspend fun findGenres(title: String, artist: String): List<String> {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isEmpty() || cleanArtist.isEmpty()) return emptyList()
        val cacheKey = "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}"
        cache[cacheKey]?.let { return it }

        val result = withContext(Dispatchers.IO) {
            val query = """recording:"${escapeLucene(cleanTitle)}" AND artist:"${escapeLucene(cleanArtist)}""""
            val searchUrl = "https://musicbrainz.org/ws/2/recording?query=${encode(query)}&fmt=json&limit=5"
            val search = requestJson(searchUrl)
            val recordings = search.optJSONArray("recordings") ?: return@withContext emptyList()
            val best = (0 until recordings.length())
                .mapNotNull { recordings.optJSONObject(it) }
                .filter { it.optInt("score", 0) >= 85 }
                .maxByOrNull { it.optInt("score", 0) }
                ?: return@withContext emptyList()
            val recordingId = best.optString("id").takeIf(String::isNotBlank)
                ?: return@withContext emptyList()

            val recording = requestJson(
                "https://musicbrainz.org/ws/2/recording/$recordingId?inc=genres+tags&fmt=json",
            )
            val direct = readTags(recording)
            if (direct.isNotEmpty()) return@withContext direct

            val credits = recording.optJSONArray("artist-credit") ?: best.optJSONArray("artist-credit")
            val artistId = credits?.optJSONObject(0)?.optJSONObject("artist")?.optString("id")
                ?.takeIf(String::isNotBlank)
                ?: return@withContext emptyList()
            val artistData = requestJson(
                "https://musicbrainz.org/ws/2/artist/$artistId?inc=genres+tags&fmt=json",
            )
            readTags(artistData)
        }
        cache[cacheKey] = result
        return result
    }

    private suspend fun requestJson(url: String): JSONObject = requestMutex.withLock {
        val wait = 1_000L - (System.currentTimeMillis() - lastRequestAt)
        if (wait > 0) delay(wait)
        val json = withContext(Dispatchers.IO) {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "GET"
                connection.connectTimeout = 12_000
                connection.readTimeout = 12_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept", "application/json")
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IllegalStateException("MusicBrainz HTTP $code")
                JSONObject(body)
            } finally {
                connection.disconnect()
            }
        }
        lastRequestAt = System.currentTimeMillis()
        json
    }

    private fun readTags(json: JSONObject): List<String> {
        val result = linkedMapOf<String, Int>()
        val genres = json.optJSONArray("genres")
        if (genres != null) {
            for (i in 0 until genres.length()) {
                val item = genres.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                if (name.isNotEmpty()) result[name] = item.optInt("count", 0)
            }
        }
        val tags = json.optJSONArray("tags")
        if (tags != null) {
            for (i in 0 until tags.length()) {
                val item = tags.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                if (name.isNotEmpty()) result.putIfAbsent(name, item.optInt("count", 0))
            }
        }
        return result.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(4)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun escapeLucene(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")
}
