package com.convx.music.account

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.convx.music.constants.SongSortType
import com.convx.music.constants.PlaylistSortType
import com.convx.music.db.MusicDatabase
import com.convx.music.db.entities.PlaylistEntity
import com.convx.music.db.entities.Event
import com.convx.music.db.entities.PlaylistSongMap
import com.convx.music.library.DataStorePendingPlaylistDeletionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.time.ZoneId

/**
 * Uploads metadata and listening signals only. Local audio bytes and filesystem paths
 * are never sent to Supabase.
 */
internal object KordCloudSync {
    private const val PREFS = "kord_cloud_sync"
    private const val DEVICE_KEY = "device_id"
    private const val PERIODIC_WORK = "kord_cloud_sync_periodic"
    private const val CONNECTIVITY_WORK = "kord_cloud_sync_when_online"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val workManager = WorkManager.getInstance(context)
        val reconnectRequest = OneTimeWorkRequestBuilder<KordCloudSyncWorker>()
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniqueWork(
            CONNECTIVITY_WORK,
            ExistingWorkPolicy.KEEP,
            reconnectRequest,
        )
        val periodicRequest = PeriodicWorkRequestBuilder<KordCloudSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            periodicRequest,
        )
    }

    suspend fun sync(context: Context, database: MusicDatabase, auth: KordAuthRepository) =
        withContext(Dispatchers.IO) {
            val (user, token) = auth.sessionForSync() ?: return@withContext
            val baseUrl = com.convx.music.BuildConfig.SUPABASE_URL.trimEnd('/')
            val apiKey = com.convx.music.BuildConfig.SUPABASE_PUBLISHABLE_KEY
            if (!baseUrl.startsWith("https://") || apiKey.isBlank()) return@withContext

            if (!isCloudSyncEnabled(baseUrl, apiKey, token, user.id)) return@withContext

            val deviceId = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(DEVICE_KEY, null)
                ?: UUID.randomUUID().toString().also {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(DEVICE_KEY, it).apply()
                }

            val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var historyCursor = preferences.getLong("history_cursor_" + user.id, 0L)
            while (true) {
                val events = database.historyEventsAfterId(afterId = historyCursor, limit = 500)
                if (events.isEmpty()) break
                val eventRows = JSONArray()
                events.forEach { entry ->
                    val metadata = entry.song.song
                    val artists = entry.song.artists.joinToString(", ") { it.name }
                    val key = trackKey(metadata.id, metadata.isLocal, metadata.title, artists, metadata.albumName)
                    val durationMs = metadata.duration.takeIf { it > 0 }?.times(1000)
                    val listenedMs = entry.event.playTime.coerceAtLeast(0L)
                    val completed = durationMs?.let { listenedMs >= it * 0.9 } ?: false
                    val skipped = durationMs?.let { listenedMs < it * 0.3 } ?: false
                    eventRows.put(
                        JSONObject()
                            .put("user_id", user.id)
                            .put("client_event_id", "$deviceId:${entry.event.id}")
                            .put("track_key", key)
                            .put("title", metadata.title)
                            .put("artist", artists)
                            .put("album", metadata.albumName)
                            .put("genre", metadata.genre ?: JSONObject.NULL)
                            .put("source", if (metadata.isLocal) "local" else "kord")
                            .put("duration_ms", durationMs ?: JSONObject.NULL)
                            .put("listened_ms", listenedMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                            .put("completed", completed)
                            .put("skipped", skipped)
                            .put("played_at", entry.event.timestamp.atZone(ZoneId.systemDefault()).toInstant().toString())
                            .put(
                                "context",
                                JSONObject()
                                    .put("device_id", deviceId)
                                    .put("artwork_url", safeArtworkUrl(metadata.thumbnailUrl) ?: JSONObject.NULL)
                            )
                    )
                }
                postRows(baseUrl, apiKey, token, "listening_events", "user_id,client_event_id", eventRows)
                historyCursor = events.last().event.id
                preferences.edit().putLong("history_cursor_" + user.id, historyCursor).apply()
                if (events.size < 500) break
            }

            // Merge catalog listening history from other Kord devices into Room.
            // Cloud event UUIDs are unique in Room, so retries never duplicate plays.
            pullCloudHistory(baseUrl, apiKey, token, user.id, deviceId, database, preferences)

            val likedSongs = database.likedSongs(SongSortType.CREATE_DATE, descending = true).first()
            val savedRows = JSONArray()
            likedSongs.forEach { song ->
                val metadata = song.song
                val artists = song.artists.joinToString(", ") { it.name }
                val key = trackKey(metadata.id, metadata.isLocal, metadata.title, artists, metadata.albumName)
                savedRows.put(
                    JSONObject()
                        .put("user_id", user.id)
                        .put("track_key", key)
                        .put("title", metadata.title)
                        .put("artist", artists)
                        .put("album", metadata.albumName)
                        .put("source", if (metadata.isLocal) "local" else "kord")
                        .put("artwork_url", safeArtworkUrl(metadata.thumbnailUrl) ?: JSONObject.NULL)
                        .put("saved_at", metadata.likedDate?.atZone(ZoneId.systemDefault())?.toInstant()?.toString() ?: JSONObject.NULL)
                )
            }
            postRows(baseUrl, apiKey, token, "saved_tracks", "user_id,track_key", savedRows)
            val likesWereInitialized = preferences.getBoolean("likes_initialized_" + user.id, false)
            if (likesWereInitialized) {
                deleteMissingSavedTracks(
                    baseUrl, apiKey, token, user.id,
                    likedSongs.map { song ->
                        val metadata = song.song
                        trackKey(
                            metadata.id,
                            metadata.isLocal,
                            metadata.title,
                            song.artists.joinToString(", ") { it.name },
                            metadata.albumName,
                        )
                    }.filterNot { it.startsWith("local:") },
                )
            }
            pullSavedTracks(baseUrl, apiKey, token, user.id, database)
            preferences.edit().putBoolean("likes_initialized_" + user.id, true).apply()

            // Retry queued local-playlist deletions before pulling remote rows; the queue survives offline periods.
            val deletionQueue = DataStorePendingPlaylistDeletionRepository(context)
            val pendingLocalPlaylistDeletes = deletionQueue.pendingBrowseIds()
                .filter { it.startsWith("LP") && it !in setOf("LP_LIKED", "LP_DOWNLOADED", "LP_TOP", "LP_CACHED", "LP_UPLOADED", "LP_LOCAL") }
                .toSet()
            if (pendingLocalPlaylistDeletes.isNotEmpty()) {
                deleteCloudPlaylistsByClientKeys(
                    baseUrl, apiKey, token, user.id, pendingLocalPlaylistDeletes.toList()
                )
                deletionQueue.removePendingBrowseIds(pendingLocalPlaylistDeletes)
            }

            // Apply tombstones from other devices before uploading local rows, so stale offline
            // copies are removed instead of resurrecting a playlist deleted elsewhere.
            pullCloudPlaylistTombstones(baseUrl, apiKey, token, user.id, database)

            val localPlaylists = database.playlists(PlaylistSortType.CREATE_DATE, descending = false).first()
                .filter { playlist ->
                    val entity = playlist.playlist
                    entity.isEditable && entity.browseId == null &&
                        entity.id !in setOf("LP_LIKED", "LP_DOWNLOADED", "LP_TOP", "LP_CACHED", "LP_UPLOADED", "LP_LOCAL")
                }
            localPlaylists.forEach { playlist ->
                val entity = playlist.playlist
                val remoteId = upsertPlaylist(
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    token = token,
                    userId = user.id,
                    localKey = entity.id,
                    name = entity.name,
                    description = entity.description,
                    artworkUrl = safeArtworkUrl(entity.thumbnailUrl),
                    updatedAt = entity.lastUpdateTime?.atZone(ZoneId.systemDefault())?.toInstant()?.toString(),
                ) ?: return@forEach
                val tracks = database.playlistSongs(entity.id).first()
                val trackRows = JSONArray()
                val trackKeys = mutableListOf<String>()
                tracks.forEachIndexed { position, entry ->
                    val metadata = entry.song.song
                    val artists = entry.song.artists.joinToString(", ") { it.name }
                    val key = trackKey(metadata.id, metadata.isLocal, metadata.title, artists, metadata.albumName)
                    trackKeys += key
                    trackRows.put(
                        JSONObject()
                            .put("playlist_id", remoteId)
                            .put("user_id", user.id)
                            .put("track_key", trackKey(metadata.id, metadata.isLocal, metadata.title, artists, metadata.albumName))
                            .put("title", metadata.title)
                            .put("artist", artists)
                            .put("album", metadata.albumName)
                            .put("source", if (metadata.isLocal) "local" else "kord")
                            .put("position", position)
                    )
                }
                postRows(baseUrl, apiKey, token, "kord_playlist_tracks", "playlist_id,track_key", trackRows)
                deleteMissingPlaylistTracks(baseUrl, apiKey, token, user.id, remoteId, trackKeys)
            }

            pullCloudPlaylists(baseUrl, apiKey, token, user.id, database)

            val device = JSONArray().put(
                JSONObject()
                    .put("user_id", user.id)
                    .put("device_key", deviceId)
                    .put("device_label", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
                    .put("platform", "android")
                    .put("last_seen_at", java.time.Instant.now().toString())
            )
            postRows(baseUrl, apiKey, token, "device_sessions", "user_id,device_key", device)
            invokeSmartProfile(baseUrl, apiKey, token)
        }

    /**
     * Restores Kord-catalog plays from other devices. Local-file events are excluded because
     * their content URIs and audio bytes are private to the device that recorded them.
     */
    private suspend fun pullCloudHistory(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        deviceId: String,
        database: MusicDatabase,
        preferences: android.content.SharedPreferences,
    ) {
        var cursorTimestamp = preferences.getString("history_pull_timestamp_" + userId, null)
        var cursorId = preferences.getString("history_pull_id_" + userId, null)
        while (true) {
            val cursorFilter = if (!cursorTimestamp.isNullOrBlank() && !cursorId.isNullOrBlank()) {
                val expression = "(played_at.gt.$cursorTimestamp,and(played_at.eq.$cursorTimestamp,id.gt.$cursorId))"
                "&or=" + java.net.URLEncoder.encode(expression, Charsets.UTF_8.name())
            } else ""
            val url = URL(
                "$baseUrl/rest/v1/listening_events?select=id,track_key,title,artist,album,source,duration_ms,listened_ms,played_at,context" +
                    "&user_id=eq.$userId&source=neq.local&track_key=like.kord:*" +
                    "&order=played_at.asc,id.asc&limit=500$cursorFilter"
            )
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            val rows = try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Kord cloud history download failed ($code): $detail")
                }
                JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                connection.disconnect()
            }
            if (rows.length() == 0) break

            var lastTimestamp = cursorTimestamp
            var lastId = cursorId
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val remoteId = row.optString("id").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val playedAt = row.optString("played_at").takeIf { it.isNotBlank() && it != "null" } ?: continue
                lastTimestamp = playedAt
                lastId = remoteId

                val eventContext = row.optJSONObject("context")
                val originDevice = eventContext?.optString("device_id")
                if (originDevice == deviceId) continue

                val trackKey = row.optString("track_key")
                val songId = trackKey.removePrefix("kord:").takeIf {
                    trackKey.startsWith("kord:") && it.isNotBlank()
                } ?: continue
                val title = row.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val artistText = row.optString("artist").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val artists = artistText.split(",").map { it.trim() }.filter(String::isNotBlank)
                val durationMs = row.optLong("duration_ms", 0L).takeIf { it > 0L }
                val listenedMs = row.optLong("listened_ms", 0L).coerceAtLeast(0L)
                val timestamp = runCatching {
                    java.time.OffsetDateTime.parse(playedAt)
                        .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
                }.getOrNull() ?: continue
                val album = row.optString("album").takeIf { it.isNotBlank() && it != "null" }
                val metadata = com.convx.music.models.MediaMetadata(
                    id = songId,
                    title = title,
                    artists = artists.map { com.convx.music.models.MediaMetadata.Artist(null, it) },
                    duration = durationMs?.div(1000L)?.toInt() ?: -1,
                    thumbnailUrl = eventContext?.optString("artwork_url")?.takeIf {
                        it.startsWith("https://") || it.startsWith("http://")
                    },
                    album = album?.let {
                        com.convx.music.models.MediaMetadata.Album("cloud-album:$songId", it)
                    },
                )
                database.withTransaction {
                    insert(metadata)
                    insert(
                        Event(
                            songId = songId,
                            timestamp = timestamp,
                            playTime = listenedMs,
                            cloudEventId = remoteId,
                        )
                    )
                }
            }
            if (!lastTimestamp.isNullOrBlank() && !lastId.isNullOrBlank()) {
                cursorTimestamp = lastTimestamp
                cursorId = lastId
                preferences.edit()
                    .putString("history_pull_timestamp_" + userId, cursorTimestamp)
                    .putString("history_pull_id_" + userId, cursorId)
                    .apply()
            }
            if (rows.length() < 500) break
        }
    }

    /** Removes cloud-catalog likes that were explicitly unliked on a device. Local-file likes are device-specific. */
    private fun deleteMissingSavedTracks(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        currentKeys: List<String>,
    ) {
        val staleFilter = if (currentKeys.isEmpty()) "" else
            "&track_key=not.in.(" + currentKeys.joinToString(",") + ")"
        val url = "$baseUrl/rest/v1/saved_tracks?user_id=eq.$userId&source=eq.kord$staleFilter"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Prefer", "return=minimal")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord cloud unlike sync failed ($code): $detail")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Pulls cloud likes into Room so a newly signed-in device receives the account's saved tracks. */
    private suspend fun pullSavedTracks(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        database: MusicDatabase,
    ) {
        val url = URL("$baseUrl/rest/v1/saved_tracks?select=track_key,title,artist,album,artwork_url&user_id=eq.$userId&source=eq.kord&order=saved_at.desc&limit=1000")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val rows = try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord cloud likes download failed ($code): $detail")
            }
            JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
        rows.length().let { count ->
            for (index in 0 until count) {
                val row = rows.optJSONObject(index) ?: continue
                val id = row.optString("track_key").removePrefix("kord:").takeIf(String::isNotBlank) ?: continue
                val title = row.optString("title").takeIf(String::isNotBlank) ?: continue
                val artist = row.optString("artist").takeIf(String::isNotBlank) ?: continue
                val artwork = row.optString("artwork_url").takeIf { it.startsWith("https://") || it.startsWith("http://") }
                val metadata = com.convx.music.models.MediaMetadata(
                    id = id,
                    title = title,
                    artists = artist.split(",").map { com.convx.music.models.MediaMetadata.Artist(null, it.trim()) },
                    duration = -1,
                    thumbnailUrl = artwork,
                    album = row.optString("album").takeIf(String::isNotBlank)?.let {
                        com.convx.music.models.MediaMetadata.Album("cloud-album:$id", it)
                    },
                    liked = true,
                    likedDate = java.time.LocalDateTime.now(),
                    inLibrary = java.time.LocalDateTime.now(),
                )
                database.withTransaction {
                    insert(metadata) { it.copy(liked = true, likedDate = java.time.LocalDateTime.now(), inLibrary = java.time.LocalDateTime.now()) }
                    setSongLiked(id, true)
                }
            }
        }
    }

    /**
     * Restores user-created cloud playlists on a second device. Local-file hashes are skipped
     * because a file URI from another Android device cannot be opened on this device.
     */
    private suspend fun pullCloudPlaylists(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        database: MusicDatabase,
    ) {
        val playlistsUrl = URL("$baseUrl/rest/v1/kord_playlists?select=id,client_playlist_key,name,description,artwork_url,updated_at&user_id=eq.$userId&deleted_at=is.null&order=updated_at.desc&limit=500")
        val playlistConnection = (playlistsUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val playlists = try {
            val code = playlistConnection.responseCode
            if (code !in 200..299) {
                val detail = playlistConnection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord cloud playlists download failed ($code): $detail")
            }
            JSONArray(playlistConnection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            playlistConnection.disconnect()
        }

        for (index in 0 until playlists.length()) {
            val remote = playlists.optJSONObject(index) ?: continue
            val remoteId = remote.optString("id").takeIf(String::isNotBlank) ?: continue
            val clientKey = remote.optString("client_playlist_key").takeIf(String::isNotBlank)
            val name = remote.optString("name").takeIf(String::isNotBlank) ?: continue
            val localId = clientKey ?: "KCS" + remoteId.replace("-", "").take(24)
            val description = remote.optString("description").takeIf { it.isNotBlank() && it != "null" }
            val artwork = remote.optString("artwork_url").takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            }
            val updatedAt = runCatching {
                java.time.OffsetDateTime.parse(remote.optString("updated_at"))
                    .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
            }.getOrNull() ?: java.time.LocalDateTime.now()

            val tracksUrl = URL("$baseUrl/rest/v1/kord_playlist_tracks?select=track_key,title,artist,album,source,position&user_id=eq.$userId&playlist_id=eq.$remoteId&order=position.asc&limit=2000")
            val trackConnection = (tracksUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            val tracks = try {
                val code = trackConnection.responseCode
                if (code !in 200..299) {
                    val detail = trackConnection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Kord cloud playlist tracks download failed ($code): $detail")
                }
                JSONArray(trackConnection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                trackConnection.disconnect()
            }

            database.withTransaction {
                val existing = playlist(localId).first()
                val cloudPlaylist = PlaylistEntity(
                    id = localId,
                    name = name,
                    createdAt = existing?.playlist?.createdAt ?: java.time.LocalDateTime.now(),
                    lastUpdateTime = updatedAt,
                    isEditable = true,
                    thumbnailUrl = artwork,
                    description = description,
                    isLocal = true,
                )
                if (existing == null) insert(cloudPlaylist) else update(cloudPlaylist)
                clearPlaylist(localId)
                var position = 0
                for (trackIndex in 0 until tracks.length()) {
                    val track = tracks.optJSONObject(trackIndex) ?: continue
                    if (track.optString("source") == "local") continue
                    val trackKey = track.optString("track_key")
                    if (!trackKey.startsWith("kord:")) continue
                    val songId = trackKey.removePrefix("kord:").takeIf(String::isNotBlank) ?: continue
                    val title = track.optString("title").takeIf(String::isNotBlank) ?: continue
                    val artistText = track.optString("artist").takeIf(String::isNotBlank).orEmpty()
                    val albumText = track.optString("album").takeIf { it.isNotBlank() && it != "null" }
                    val metadata = com.convx.music.models.MediaMetadata(
                        id = songId,
                        title = title,
                        artists = artistText.split(",").filter(String::isNotBlank).map {
                            com.convx.music.models.MediaMetadata.Artist(null, it.trim())
                        },
                        duration = -1,
                        album = albumText?.let {
                            com.convx.music.models.MediaMetadata.Album("cloud-album:$songId", it)
                        },
                    )
                    insert(metadata)
                    insert(PlaylistSongMap(playlistId = localId, songId = songId, position = position++))
                }
            }
        }
    }

    private fun invokeSmartProfile(baseUrl: String, apiKey: String, token: String) {
        val connection = (URL("$baseUrl/functions/v1/kord-smart-profile").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord Smart profile update failed ($code): $detail")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun upsertPlaylist(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        localKey: String,
        name: String,
        description: String?,
        artworkUrl: String?,
        updatedAt: String?,
    ): String? {
        val payload = JSONArray().put(
            JSONObject()
                .put("user_id", userId)
                .put("client_playlist_key", localKey)
                .put("name", name)
                .put("description", description ?: JSONObject.NULL)
                .put("artwork_url", artworkUrl ?: JSONObject.NULL)
                .put("updated_at", updatedAt ?: java.time.Instant.now().toString())
        )
        val connection = (URL("$baseUrl/rest/v1/kord_playlists?on_conflict=user_id,client_playlist_key").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Prefer", "resolution=merge-duplicates,return=representation")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val raw = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("Kord playlist sync failed ($code): $raw")
            return JSONArray(raw).optJSONObject(0)?.optString("id")?.takeIf(String::isNotBlank)
        } finally {
            connection.disconnect()
        }
    }

    /** Removes cloud-deleted playlists from this device before local upload can resurrect them. */
    private suspend fun pullCloudPlaylistTombstones(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        database: MusicDatabase,
    ) {
        val url = URL(
            "$baseUrl/rest/v1/kord_playlists?select=client_playlist_key&user_id=eq.$userId&deleted_at=not.is.null&client_playlist_key=not.is.null&limit=1000"
        )
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        val rows = try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord playlist tombstones download failed ($code): $detail")
            }
            JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
        for (index in 0 until rows.length()) {
            val key = rows.optJSONObject(index)?.optString("client_playlist_key")
                ?.takeIf { it.startsWith("LP") } ?: continue
            val existing = database.playlist(key).first() ?: continue
            if (!existing.playlist.isEditable || existing.playlist.browseId != null) continue
            database.withTransaction { delete(existing.playlist) }
        }
    }

    /** Applies offline-queued local playlist deletions as durable cloud tombstones. */
    private fun deleteCloudPlaylistsByClientKeys(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        clientKeys: List<String>,
    ) {
        clientKeys.chunked(100).forEach { batch ->
            val filter = batch.joinToString(",")
            val url = "$baseUrl/rest/v1/kord_playlists?user_id=eq.$userId&client_playlist_key=in.($filter)"
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PATCH"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Prefer", "return=minimal")
            }
            try {
                connection.outputStream.use {
                    it.write(JSONObject().put("deleted_at", java.time.Instant.now().toString())
                        .toString().toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Kord cloud playlist deletion failed ($code): $detail")
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun deleteMissingPlaylistTracks(
        baseUrl: String,
        apiKey: String,
        token: String,
        userId: String,
        playlistId: String,
        currentTrackKeys: List<String>,
    ) {
        val staleFilter = if (currentTrackKeys.isEmpty()) "" else
            "&track_key=not.in.(" + currentTrackKeys.joinToString(",") + ")"
        val url = "$baseUrl/rest/v1/kord_playlist_tracks?user_id=eq.$userId&playlist_id=eq.$playlistId$staleFilter"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Prefer", "return=minimal")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Kord stale playlist track cleanup failed ($code): $detail")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun isCloudSyncEnabled(baseUrl: String, apiKey: String, token: String, userId: String): Boolean {
        val connection = (URL("$baseUrl/rest/v1/user_preferences?select=cloud_sync_enabled&user_id=eq.$userId").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 15000
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Could not read Kord cloud sync preference ($code)")
            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            val rows = JSONArray(raw)
            return if (rows.length() == 0) true else rows.getJSONObject(0).optBoolean("cloud_sync_enabled", true)
        } finally {
            connection.disconnect()
        }
    }

    private fun safeArtworkUrl(value: String?): String? =
        value?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }

    private fun trackKey(id: String, local: Boolean, title: String, artist: String, album: String?): String {
        if (!local) return "kord:$id"
        val stableMetadata = listOf(title.trim(), artist.trim(), album.orEmpty().trim())
            .joinToString("|").lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(stableMetadata.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "local:$digest"
    }

    private fun postRows(
        baseUrl: String,
        apiKey: String,
        token: String,
        table: String,
        conflict: String,
        rows: JSONArray,
    ) {
        if (rows.length() == 0) return
        var start = 0
        while (start < rows.length()) {
            val batch = JSONArray()
            for (index in start until minOf(start + 100, rows.length())) batch.put(rows.getJSONObject(index))
            val connection = (URL("$baseUrl/rest/v1/$table?on_conflict=$conflict").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("apikey", apiKey)
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Prefer", "resolution=merge-duplicates,return=minimal")
            }
            try {
                connection.outputStream.use { it.write(batch.toString().toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Kord cloud sync failed for $table ($code): $detail")
                }
            } finally {
                connection.disconnect()
            }
            start += 100
        }
    }
}

internal class KordCloudSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        val database = GlobalContext.get().get<MusicDatabase>()
        val auth = KordAuthRepository(applicationContext)
        auth.restore()
        KordCloudSync.sync(applicationContext, database, auth)
        Result.success()
    } catch (error: Exception) {
        // Keep transient network/auth-refresh failures queued for Android's backoff scheduler.
        if (runAttemptCount < 10) Result.retry() else Result.failure()
    }
}
