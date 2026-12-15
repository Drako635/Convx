package com.convx.music.spotify

import android.content.Context
import android.net.Uri
import com.music.spotify.auth.SpotifyAuthorization
import com.music.spotify.auth.SpotifyAuthorizationService
import com.music.spotify.auth.SpotifySession
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** OAuth Authorization Code + PKCE coordinator. Tokens are persisted by the encrypted session store. */
class SpotifyOAuthManager(context: Context, private val session: SpotifySession, private val api: SpotifyAuthorizationService) {
    private val prefs = context.applicationContext.getSharedPreferences("spotify_oauth_pending", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    fun createAuthorizationUrl(clientId: String, redirectUri: String): String {
        require(clientId.matches(Regex("[a-fA-F0-9]{32}")))
        val pkce = SpotifyAuthorization.create()
        check(prefs.edit().putString("state", pkce.state).putString("verifier", pkce.verifier).putString("redirect", redirectUri).commit())
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId).appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirectUri).appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", pkce.challenge).appendQueryParameter("state", pkce.state)
            .appendQueryParameter("scope", SCOPES).build().toString()
    }
    suspend fun completeCallback(uri: Uri): Boolean = mutex.withLock {
        if (uri.scheme != "com.convx.music" || uri.host != "spotify" || uri.path != "/login") return@withLock false
        val state = prefs.getString("state", null) ?: throw IllegalStateException("Spotify: no se encontró la autorización pendiente. Volvé a iniciar la conexión.")
        val verifier = prefs.getString("verifier", null) ?: throw IllegalStateException("Spotify: falta el verificador PKCE. Volvé a iniciar la conexión.")
        val redirect = prefs.getString("redirect", null) ?: throw IllegalStateException("Spotify: falta la dirección de retorno. Volvé a iniciar la conexión.")
        if (uri.getQueryParameter("state") != state) throw IllegalStateException("Spotify devolvió un estado de autorización distinto. Cerrá el flujo e intentá conectar otra vez.")
        val error = uri.getQueryParameter("error")
        if (!error.isNullOrBlank()) { prefs.edit().clear().commit(); throw IllegalStateException("Spotify authorization was denied: $error") }
        val code = uri.getQueryParameter("code")?.takeIf(String::isNotBlank) ?: throw IllegalStateException("Spotify volvió a Kord sin un código de autorización.")
        session.accept(api.exchange(CLIENT_ID, code, verifier, redirect))
        prefs.edit().clear().commit()
        true
    }
    companion object {
        const val CLIENT_ID = "b71a7165a713496aa435019b3e497660"
        const val REDIRECT_URI = "com.convx.music://spotify/login"
        const val SCOPES = "user-read-private user-read-email playlist-read-private playlist-read-collaborative user-library-read"
    }
}
