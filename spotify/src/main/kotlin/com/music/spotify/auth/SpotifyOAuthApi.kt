package com.music.spotify.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

class SpotifyOAuthApi(
    private val client: HttpClient = HttpClient(OkHttp) {
        expectSuccess = false
        followRedirects = false
        install(HttpTimeout) { requestTimeoutMillis = 20_000; connectTimeoutMillis = 10_000; socketTimeoutMillis = 15_000 }
    },
    private val tokenUrl: String = "https://accounts.spotify.com/api/token",
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : SpotifyAuthorizationService {
    override suspend fun exchange(clientId: String, code: String, verifier: String, redirectUri: String): SpotifyTokens {
        require(clientId.matches(Regex("[a-fA-F0-9]{32}"))) { "Spotify Client ID inválido." }
        require(code.isNotBlank() && verifier.matches(Regex("[A-Za-z0-9._~-]{43,128}"))) { "La respuesta de autorización de Spotify está incompleta." }
        require(redirectUri.isNotBlank()) { "Falta el redirect URI de Spotify." }
        return request(clientId, Parameters.build {
            append("grant_type", "authorization_code")
            append("client_id", clientId)
            append("code", code)
            append("code_verifier", verifier)
            append("redirect_uri", redirectUri)
        })
    }

    override suspend fun refresh(tokens: SpotifyTokens): SpotifyTokens {
        val refreshToken = tokens.refreshToken?.takeIf(String::isNotBlank)
            ?: throw SpotifyAuthException(SpotifyAuthFailure.EXPIRED, "Spotify no entregó un refresh token. Volvé a conectar la cuenta.")
        val updated = request(tokens.clientId, Parameters.build {
            append("grant_type", "refresh_token")
            append("refresh_token", refreshToken)
            append("client_id", tokens.clientId)
        })
        return updated.copy(refreshToken = updated.refreshToken ?: refreshToken)
    }

    private suspend fun request(clientId: String, parameters: Parameters): SpotifyTokens {
        try {
            val response = client.submitForm(tokenUrl, parameters)
            val body = response.bodyAsText()
            if (body.length > 65_536) throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "Spotify devolvió una respuesta demasiado grande.")
            val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            if (response.status.value !in 200..299) {
                val error = json?.get("error")?.jsonPrimitive?.contentOrNull.orEmpty()
                val description = json?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?.replace(Regex("[\\r\\n\\t]"), " ")?.take(240)
                val reason = when (error) {
                    "invalid_grant" -> SpotifyAuthFailure.EXPIRED
                    "access_denied" -> SpotifyAuthFailure.DENIED
                    else -> if (response.status.value >= 500 || response.status.value == 429) SpotifyAuthFailure.CONNECTION else SpotifyAuthFailure.INVALID_RESPONSE
                }
                val detail = buildString {
                    append("Spotify rechazó la conexión (HTTP ${response.status.value}")
                    if (error.isNotBlank()) append(", ${error.take(80)}")
                    append(").")
                    if (!description.isNullOrBlank()) append(" ").append(description)
                    if (error == "invalid_client") append(" Revisá el Client ID y el tipo de aplicación en Spotify Developer Dashboard.")
                    if (error == "invalid_grant") append(" El código PKCE venció o no coincide; iniciá una autorización nueva.")
                }
                throw SpotifyAuthException(reason, detail)
            }
            val payload = json ?: throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "Spotify respondió correctamente, pero el contenido no es JSON válido.")
            val access = payload["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                ?: throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "Spotify no incluyó el token de acceso.")
            if (payload["token_type"]?.jsonPrimitive?.contentOrNull?.equals("Bearer", true) != true)
                throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "Spotify devolvió un tipo de token inesperado.")
            val expires = payload["expires_in"]?.jsonPrimitive?.longOrNull?.takeIf { it in 1..86_400 }
                ?: throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "Spotify devolvió una duración de token inválida.")
            val now = nowMillis()
            if (now <= 0 || now > Long.MAX_VALUE - expires * 1000)
                throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "No se pudo validar la expiración del token de Spotify.")
            return SpotifyTokens(clientId, access, payload["refresh_token"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank), now + expires * 1000)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SpotifyAuthException) {
            throw error
        } catch (error: java.io.IOException) {
            throw SpotifyAuthException(SpotifyAuthFailure.CONNECTION, "No se pudo contactar con Spotify. Revisá tu conexión e intentá otra vez.", error)
        } catch (error: Exception) {
            throw SpotifyAuthException(SpotifyAuthFailure.INVALID_RESPONSE, "No se pudo interpretar la respuesta de autorización de Spotify.", error)
        }
    }
}
