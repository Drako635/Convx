package com.convx.music.account

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import com.convx.music.ui.ios.compat.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.convx.music.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import com.convx.music.db.MusicDatabase

private const val SESSION_PREFS = "kord_auth_session"
private const val SESSION_VALUE = "encrypted_session"
private const val KEY_ALIAS = "kord_supabase_session_key"

data class KordUser(val id: String, val email: String)

sealed interface KordAuthState {
    data object Loading : KordAuthState
    data object SignedOut : KordAuthState
    data class SignedIn(val user: KordUser) : KordAuthState
}

class KordAuthRepository(private val context: Context) {
    companion object {
        // Keep the authenticated state available to MusicService in the same process.
        // The service creates its own repository instance and must not depend on a
        // second Keystore read immediately after the account was signed in.
        @Volatile private var signedInInProcess: Boolean = false
    }

    private val mutableState = MutableStateFlow<KordAuthState>(KordAuthState.Loading)
    val state = mutableState.asStateFlow()

    private val baseUrl = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val apiKey = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun restore() = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isBlank()) {
            signedInInProcess = false
            mutableState.value = KordAuthState.SignedOut
            return@withContext
        }
        val stored = runCatching { readSession() }.getOrNull()
        if (stored == null) {
            signedInInProcess = false
            mutableState.value = KordAuthState.SignedOut
            return@withContext
        }
        val session = try {
            if (stored.optLong("expires_at", 0L) <= System.currentTimeMillis() / 1000L + 30L) {
                try {
                    refresh(stored.getString("refresh_token"))
                } catch (networkError: java.io.IOException) {
                    // Keep the encrypted cached identity while offline so local playback
                    // remains available; cloud operations will retry when connectivity returns.
                    stored
                }
            } else stored
        } catch (authError: Exception) {
            signedInInProcess = false
            clearSession()
            mutableState.value = KordAuthState.SignedOut
            return@withContext
        }
        val user = session.optJSONObject("user")
        val id = user?.optString("id").orEmpty()
        val email = user?.optString("email").orEmpty()
        if (id.isBlank()) {
            signedInInProcess = false
            clearSession()
            mutableState.value = KordAuthState.SignedOut
        } else {
            signedInInProcess = true
            writeSession(session)
            val kordUser = KordUser(id, email)
            mutableState.value = KordAuthState.SignedIn(kordUser)
            runCatching { syncAccountBasics(kordUser, session.getString("access_token")) }
        }
    }

    suspend fun signIn(email: String, password: String): String? = withContext(Dispatchers.IO) {
        val response = request(
            "/auth/v1/token?grant_type=password",
            JSONObject().put("email", email).put("password", password)
        )
        acceptSession(response)
        null
    }

    suspend fun signUp(email: String, password: String): String? = withContext(Dispatchers.IO) {
        val response = request(
            "/auth/v1/signup",
            JSONObject().put("email", email).put("password", password)
        )
        if (response.has("access_token")) {
            acceptSession(response)
            null
        } else {
            "Revisá tu correo para confirmar la cuenta y después iniciá sesión."
        }
    }

    // Credential Manager shows Google's account chooser as an in-app system bottom sheet.
    suspend fun signInWithGoogle(activityContext: Context) {
        // This is an explicit sign-in button, so use Google's dedicated
        // Sign in with Google option. GetGoogleIdOption can return
        // NoCredentialException on devices without an already-authorized
        // credential, even when a Google account is present on the phone.
        val googleOption = GetSignInWithGoogleOption.Builder(
            BuildConfig.GOOGLE_WEB_CLIENT_ID
        ).build()
        // The token is exchanged directly with Supabase; no redirect URI or browser is involved.
        val credentialRequest = GetCredentialRequest.Builder()
            .addCredentialOption(googleOption)
            .build()
        val credential = CredentialManager.create(activityContext)
            .getCredential(activityContext, credentialRequest).credential
        require(credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Google no devolvió una credencial válida."
        }
        val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
        require(idToken.isNotBlank()) { "Google no devolvió un token de acceso." }
        val response = withContext(Dispatchers.IO) {
            request(
                "/auth/v1/token?grant_type=id_token",
                JSONObject().put("provider", "google").put("id_token", idToken),
            )
        }
        acceptSession(response)
    }    
    /** Compatibility handler for OAuth callbacks created by older installed builds. */
    suspend fun completeGoogleSignIn(uri: Uri) = withContext(Dispatchers.IO) {
        require(uri.scheme == "com.convx.music" && uri.host == "auth" && uri.path == "/callback") {
            "Enlace de inicio de sesión de Kord no válido."
        }
        uri.getQueryParameter("error_description")?.let { error(it) }
        val code = uri.getQueryParameter("code").orEmpty()
        require(code.isNotBlank()) { "Google no devolvió el código de autorización." }
        val verifier = readOAuthVerifier() ?: error("La solicitud de Google venció. Volvé a intentarlo.")
        val response = request(
            "/auth/v1/token?grant_type=pkce",
            JSONObject().put("auth_code", code).put("code_verifier", verifier),
        )
        acceptSession(response)
        clearOAuthVerifier()
    }

    private fun writeOAuthVerifier(verifier: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(verifier.toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.allocate(4 + cipher.iv.size + encrypted.size)
            .putInt(cipher.iv.size).put(cipher.iv).put(encrypted).array()
        context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit()
            .putString("oauth_pkce_verifier", Base64.encodeToString(buffer, Base64.NO_WRAP))
            .apply()
    }

    private fun readOAuthVerifier(): String? {
        val encoded = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
            .getString("oauth_pkce_verifier", null) ?: return null
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val buffer = ByteBuffer.wrap(bytes)
        val iv = ByteArray(buffer.int).also(buffer::get)
        val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun clearOAuthVerifier() {
        context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit()
            .remove("oauth_pkce_verifier").apply()
    }

    /** True when this installation has a persisted Kord account session. */
    fun hasSignedInSession(): Boolean {
        if (signedInInProcess) return true
        return runCatching {
            val session = readSession() ?: return@runCatching false
            session.optJSONObject("user")?.optString("id").orEmpty().isNotBlank() &&
                session.optString("refresh_token").isNotBlank()
        }.getOrDefault(false)
    }

    internal suspend fun sessionForSync(): Pair<KordUser, String>? = withContext(Dispatchers.IO) {
        val stored = runCatching { readSession() }.getOrNull() ?: return@withContext null
        val session = runCatching {
            if (stored.optLong("expires_at", 0L) <= System.currentTimeMillis() / 1000L + 60L) {
                refresh(stored.getString("refresh_token"))
            } else stored
        }.getOrNull() ?: return@withContext null
        val user = session.optJSONObject("user") ?: return@withContext null
        val id = user.optString("id")
        val access = session.optString("access_token")
        if (id.isBlank() || access.isBlank()) return@withContext null
        writeSession(session)
        KordUser(id, user.optString("email")) to access
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val session = runCatching { readSession() }.getOrNull()
        val token = session?.optString("access_token").orEmpty()
        if (token.isNotBlank()) {
            runCatching { request("/auth/v1/logout", JSONObject(), token) }
        }
        signedInInProcess = false
        clearSession()
        mutableState.value = KordAuthState.SignedOut
    }

    private suspend fun acceptSession(response: JSONObject) {
        val user = response.optJSONObject("user") ?: error("Supabase no devolvió el usuario.")
        val access = response.optString("access_token")
        val refresh = response.optString("refresh_token")
        require(access.isNotBlank() && refresh.isNotBlank()) {
            "La cuenta requiere confirmación por correo antes de iniciar sesión."
        }
        val expiresIn = response.optLong("expires_in", 3600L)
        response.put("expires_at", System.currentTimeMillis() / 1000L + expiresIn)
        writeSession(response)
        signedInInProcess = true
        val kordUser = KordUser(user.getString("id"), user.optString("email"))
        mutableState.value = KordAuthState.SignedIn(kordUser)
        runCatching { syncAccountBasics(kordUser, access) }
    }

    private fun syncAccountBasics(user: KordUser, accessToken: String) {
        val displayName = user.email.substringBefore("@").takeIf { it.isNotBlank() }
        restUpsert(
            "profiles",
            "id",
            JSONObject().put("id", user.id).put("display_name", displayName)
        , accessToken)
        restUpsert(
            "user_preferences",
            "user_id",
            JSONObject().put("user_id", user.id)
                .put("learning_enabled", true)
                .put("proactive_enabled", true)
                .put("cloud_sync_enabled", true)
        , accessToken)
    }

    private fun restUpsert(table: String, conflictColumn: String, payload: JSONObject, accessToken: String) {
        val connection = (URL("$baseUrl/rest/v1/$table?on_conflict=$conflictColumn").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Prefer", "resolution=ignore-duplicates,return=minimal")
            outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("No se pudo sincronizar el perfil ($code): $detail")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun refresh(refreshToken: String): JSONObject {
        val response = request(
            "/auth/v1/token?grant_type=refresh_token",
            JSONObject().put("refresh_token", refreshToken)
        )
        response.put("expires_at", System.currentTimeMillis() / 1000L + response.optLong("expires_in", 3600L))
        return response
    }

    private fun request(path: String, body: JSONObject?, bearer: String? = null): JSONObject {
        check(baseUrl.startsWith("https://") && apiKey.isNotBlank()) {
            "Falta configurar Supabase URL y publishable key en esta compilación."
        }
        val connection = (URL("$baseUrl$path").openConnection() as HttpURLConnection).apply {
            requestMethod = if (body == null) "GET" else "POST"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${bearer ?: apiKey}")
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            if (code !in 200..299) {
                val message = json.optString("msg").ifBlank {
                    json.optString("message").ifBlank { json.optString("error_description") }
                }
                throw IllegalStateException(message.ifBlank { "Error de Supabase ($code)." })
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    private fun readSession(): JSONObject? {
        val encrypted = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
            .getString(SESSION_VALUE, null) ?: return null
        val bytes = Base64.decode(encrypted, Base64.DEFAULT)
        val buffer = ByteBuffer.wrap(bytes)
        val iv = ByteArray(buffer.int).also(buffer::get)
        val cipherText = ByteArray(buffer.remaining()).also(buffer::get)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return JSONObject(String(cipher.doFinal(cipherText), Charsets.UTF_8))
    }

    private fun writeSession(session: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(session.toString().toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size).put(iv).put(encrypted).array()
        context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit()
            .putString(SESSION_VALUE, Base64.encodeToString(buffer, Base64.NO_WRAP))
            .apply()
    }

    private fun clearSession() {
        context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit()
            .remove(SESSION_VALUE).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}

@Composable
fun KordAccountGate(database: MusicDatabase, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { KordAuthRepository(context.applicationContext) }
    val state by repository.state.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val spanish = remember { java.util.Locale.getDefault().language == "es" }
    LaunchedEffect(repository) { repository.restore() }

    LaunchedEffect(state) {
        val signedIn = state as? KordAuthState.SignedIn ?: return@LaunchedEffect
        runCatching { KordCloudSync.sync(context.applicationContext, database, repository) }
        KordCloudSync.schedule(context.applicationContext)
    }

    when (state) {
        is KordAuthState.SignedIn -> content()
        KordAuthState.Loading -> MaterialTheme(
            colorScheme = darkColorScheme(
                background = Color(0xFF050609),
                surface = Color(0xFF0B0E14),
                onSurface = Color(0xFFF5F6FA),
                primary = Color(0xFFB8C9FF),
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF050609)) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(color = Color(0xFFB8C9FF))
                    Spacer(Modifier.height(12.dp))
                    Text(if (spanish) "Conectando con Kord…" else "Connecting to Kord…")
                }
            }
        }
        KordAuthState.SignedOut -> MaterialTheme(
            colorScheme = darkColorScheme(
                background = Color(0xFF050609),
                surface = Color(0xFF111722),
                onSurface = Color(0xFFF5F6FA),
                onSurfaceVariant = Color(0xFFA5ADBC),
                primary = Color(0xFFB8C9FF),
                onPrimary = Color(0xFF111722),
                error = Color(0xFFFF8B9A),
            )
        ) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF050609)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                listOf(Color(0xFF111827), Color(0xFF050609), Color(0xFF020306))
                            )
                        )
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .widthIn(max = 440.dp)
                            .clip(RoundedCornerShape(32.dp))
                            .background(Color.White.copy(alpha = 0.075f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(32.dp))
                            .padding(horizontal = 24.dp, vertical = 30.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("Kord", style = MaterialTheme.typography.displayMedium, color = Color.White)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (spanish) "Tu música, tu cuenta, en todos tus dispositivos." else "Your music, your account, across your devices.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color(0xFFD5DAE5),
                        )
                        Spacer(Modifier.height(28.dp))
                        if (message != null) {
                            Spacer(Modifier.height(12.dp))
                            Text(message!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.height(20.dp))
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    message = null
                                    runCatching { repository.signInWithGoogle(context) }
                                        .onFailure { message = it.message ?: if (spanish) "No se pudo iniciar sesión con Google." else "Google sign-in failed." }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            if (busy) CircularProgressIndicator()
                            else Text(if (spanish) "Continuar con Google" else "Continue with Google")
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (spanish) "Iniciá sesión de forma segura con tu cuenta de Google. Kord no utiliza acceso por correo y contraseña." else "Sign in securely with your Google account. Kord does not use email and password sign-in.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(24.dp))
                        Text(
                            if (spanish) "Tu música local permanece en el dispositivo. La cuenta permite sincronizar tus datos y preferencias." else "Your local music stays on your device. Your account enables syncing your data and preferences.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
