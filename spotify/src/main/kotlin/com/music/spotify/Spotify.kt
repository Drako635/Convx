package com.music.spotify

import com.music.spotify.models.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Spotify Web API client using OAuth bearer tokens and public REST endpoints. */
object Spotify {
    @Volatile var accessToken: String? = null
    @Volatile var clientId: String = ""
    private const val API = "https://api.spotify.com/v1"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val client by lazy { HttpClient(OkHttp) { expectSuccess = false } }

    class SpotifyException(val statusCode: Int, override val message: String, val retryAfterSec: Long = 0) : Exception(message)

    private suspend inline fun <reified T> getApi(path: String): T {
        val token = accessToken ?: throw SpotifyException(401, "Not connected to Spotify")
        val response = client.get("$API$path") {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
        }
        if (response.status == HttpStatusCode.Unauthorized) throw SpotifyException(401, "Spotify session expired")
        if (response.status == HttpStatusCode.TooManyRequests) throw SpotifyException(429, "Spotify rate limit reached", response.headers["Retry-After"]?.toLongOrNull() ?: 2L)
        if (response.status.value !in 200..299) throw SpotifyException(response.status.value, "Spotify API error ${response.status.value}: ${response.bodyAsText().take(500)}")
        return json.decodeFromString(response.bodyAsText())
    }

    suspend fun me(): Result<SpotifyUser> = runCatching { getApi("/me") }

    suspend fun myPlaylists(limit: Int = 50, offset: Int = 0): Result<SpotifyPaging<SpotifyPlaylist>> =
        runCatching { getApi("/me/playlists?limit=$limit&offset=$offset") }

    suspend fun playlistTracks(playlistId: String, limit: Int = 100, offset: Int = 0): Result<SpotifyPaging<SpotifyPlaylistTrack>> = runCatching {
        require(playlistId.matches(Regex("[A-Za-z0-9]{10,64}"))) { "Invalid Spotify playlist ID" }
        getApi("/playlists/$playlistId/tracks?limit=$limit&offset=$offset")
    }

    suspend fun likedSongs(limit: Int = 50, offset: Int = 0): Result<SpotifyPaging<SpotifySavedTrack>> =
        runCatching { getApi("/me/tracks?limit=$limit&offset=$offset") }

    /** No public API equivalent exists for Spotify's personalized Web Player home feed. */
    suspend fun homeFeed(clientId: String, timeZone: String, language: String): Result<List<SpotifyHomeShelf>> =
        Result.success(emptyList())
}
