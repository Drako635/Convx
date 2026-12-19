package com.convx.music.viewmodels

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.spotify.Spotify
import com.music.spotify.SpotifyAuth
import com.music.spotify.SpotifyHomeItem
import com.music.spotify.SpotifyHomeItemType
import com.music.spotify.SpotifyHomeShelf
import com.music.spotify.SpotifyMapper
import com.music.spotify.models.SpotifyPlaylist
import com.music.spotify.models.SpotifyImage
import com.music.spotify.models.SpotifyTrack
import com.convx.music.constants.SpotifySessionKey
import com.convx.music.constants.PlaylistSortType
import com.convx.music.db.MusicDatabase
import com.convx.music.db.entities.ArtistEntity
import com.convx.music.db.entities.PlaylistEntity
import com.convx.music.db.entities.PlaylistSongMap
import com.convx.music.db.entities.Song
import com.convx.music.db.entities.SongEntity
import com.convx.music.models.MediaMetadata
import com.convx.music.models.toMediaMetadata
import com.music.innertube.SearchFilter
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.convx.music.utils.SyncUtils
import com.convx.music.utils.dataStore
import com.convx.music.utils.reportException
import com.convx.music.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.security.MessageDigest

@Serializable
data class SpotifySession(
    val spDc: String,
    val spKey: String? = null,
    val accessToken: String? = null,
    val expiresAt: Long = 0,
    val clientId: String? = null,
    val accountName: String? = null,
    val accountAvatarUrl: String? = null,
)

data class SpotifyImportUiState(
    val isAuthenticated: Boolean = false,
    val accountName: String = "",
    val accountAvatarUrl: String? = null,
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val likedSongsCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val homeShelves: List<SpotifyHomeShelf> = emptyList(),
    val isHomeFeedLoading: Boolean = false,
    val homeFeedErrorMessage: String? = null,
)

data class SpotifyImportProgress(
    val playlistName: String,
    val currentSongIndex: Int,
    val totalSongs: Int,
    val percent: Float,
    val isFinished: Boolean = false,
    val currentPlaylistIndex: Int = 1,
    val totalPlaylists: Int = 1,
    val overallPercent: Float = percent,
)

private data class PlaylistImportData(
    val title: String,
    val songs: List<Song>,
    val localPlaylistId: String,
    val thumbnailUrl: String?,
    val sourceSignature: String? = null
)

class SpotifyImportViewModel(
    private val context: Context,
    private val database: MusicDatabase,
    private val syncUtils: SyncUtils,
    private val applicationScope: CoroutineScope,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SpotifyImportUiState(isLoading = true))
    val uiState: StateFlow<SpotifyImportUiState> = _uiState.asStateFlow()

    private val _importProgress = MutableStateFlow<SpotifyImportProgress?>(null)
    val importProgress: StateFlow<SpotifyImportProgress?> = _importProgress.asStateFlow()

    private var importJob: Job? = null
    private var homeFeedJob: Job? = null
    private var periodicPlaylistSyncJob: Job? = null
    private var spotifyChartsJob: Job? = null
    @Volatile private var spotifyChartsFetchedAt = 0L
    private val spotifyChartsRefreshIntervalMs = 6 * 60 * 60_000L
    val spotifyGlobalTopSongs = MutableStateFlow<List<SongItem>>(emptyList())
    private val authMutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
    }

    init {
        restoreSession()
    }

    private suspend fun getSession(): SpotifySession? {
        val prefs = context.dataStore.data.first()
        val sessionJson = prefs[SpotifySessionKey]
        return if (!sessionJson.isNullOrBlank()) {
            json.decodeFromString<SpotifySession>(sessionJson)
        } else {
            null
        }
    }

    private suspend fun saveSession(session: SpotifySession) {
        context.dataStore.edit { prefs ->
            prefs[SpotifySessionKey] = json.encodeToString(session)
        }
    }

    private suspend fun ensureAuthenticated(forceRefresh: Boolean = false): SpotifySession = authMutex.withLock {
        val session = getSession() ?: throw IllegalStateException("Not connected to Spotify")
        if (!forceRefresh && session.accessToken != null && session.expiresAt > System.currentTimeMillis() + 60_000L) {
            Spotify.accessToken = session.accessToken
            Spotify.clientId = session.clientId.orEmpty()
            session
        } else {
            refreshSession(session.spDc, session.spKey.orEmpty())
        }
    }

    private suspend fun refreshWithCookies(spDc: String, spKey: String): SpotifySession =
        authMutex.withLock { refreshSession(spDc, spKey) }

    private suspend fun refreshSession(spDc: String, spKey: String): SpotifySession = withContext(Dispatchers.IO) {
        val token = SpotifyAuth.fetchAccessToken(spDc, spKey).getOrThrow()
        Spotify.accessToken = token.accessToken
        Spotify.clientId = token.clientId
        val profileResult = Spotify.me()
        if ((profileResult.exceptionOrNull() as? Spotify.SpotifyException)?.statusCode == 401) profileResult.getOrThrow()
        val profile = profileResult.getOrNull()

        val newSession = SpotifySession(
            spDc = spDc,
            spKey = spKey,
            accessToken = token.accessToken,
            expiresAt = token.accessTokenExpirationTimestampMs,
            clientId = token.clientId,
            accountName = profile?.displayName,
            accountAvatarUrl = profile?.images?.firstOrNull()?.url
        )
        saveSession(newSession)
        _uiState.update {
            it.copy(
                isAuthenticated = true,
                accountName = newSession.accountName.orEmpty(),
                accountAvatarUrl = newSession.accountAvatarUrl,
                isLoading = false
            )
        }
        newSession
    }

    fun restoreSession() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val session = getSession()
                if (session == null) {
                    _uiState.update { it.copy(isAuthenticated = false, isLoading = false) }
                    return@launch
                }
                if (session.accessToken != null && session.expiresAt > System.currentTimeMillis() + 60_000L) {
                    Spotify.accessToken = session.accessToken
                    Spotify.clientId = session.clientId.orEmpty()
                    _uiState.update {
                        it.copy(
                            isAuthenticated = true,
                            accountName = session.accountName.orEmpty(),
                            accountAvatarUrl = session.accountAvatarUrl,
                            isLoading = false
                        )
                    }
                    loadSources()
                    loadHomeFeed()
                } else {
                    runCatching { refreshWithCookies(session.spDc, session.spKey.orEmpty()) }
                        .onSuccess {
                            loadSources()
                            loadHomeFeed()
                        }
                        .onFailure { error ->
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            val expired = (error as? Spotify.SpotifyException)?.statusCode == 401
                            if (expired) {
                                context.dataStore.edit { it.remove(SpotifySessionKey) }
                                Spotify.accessToken = null
                                Spotify.clientId = ""
                            }
                            _uiState.update {
                                it.copy(
                                    isAuthenticated = false,
                                    isLoading = false,
                                    errorMessage = if (expired) "Session expired. Please log in again."
                                        else "Spotify is temporarily unavailable. Your saved session has been kept; try connecting again."
                                )
                            }
                        }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isAuthenticated = false,
                        isLoading = false,
                        errorMessage = e.message ?: "Failed to restore session"
                    )
                }
            }
        }
    }

    fun connectWithCookies(spDc: String, spKey: String) {
        if (spDc.isBlank()) return
        homeFeedJob?.cancel()
        homeFeedJob = null
        _uiState.update { SpotifyImportUiState(isLoading = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { refreshWithCookies(spDc, spKey) }
                .onSuccess {
                    loadSources()
                    loadHomeFeed()
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = error.message ?: "Failed to connect to Spotify"
                        )
                    }
                }
        }
    }

    fun loadSources() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                ensureAuthenticated()
                val meResult = Spotify.me().getOrThrow()
                val likedSongsResult = Spotify.likedSongs(limit = 1, offset = 0).getOrThrow()

                val playlistsList = mutableListOf<SpotifyPlaylist>()
                var offset = 0
                val limit = 50
                while (true) {
                    val page = spotifyCallWithTokenRetry {
                        Spotify.myPlaylists(limit = limit, offset = offset).getOrThrow()
                    }
                    if (page.items.isEmpty()) break
                    playlistsList.addAll(page.items)
                    val nextOffset = offset + page.items.size
                    if (nextOffset <= offset) break
                    offset = nextOffset
                    // Spotify can return a short page while still reporting more results.
                    // Trust the server's total count instead of truncating at page-size.
                    if (page.total > 0 && offset >= page.total) break
                }

                val availablePlaylists = playlistsList.distinctBy { it.id }
                _uiState.update {
                    it.copy(
                        playlists = availablePlaylists,
                        likedSongsCount = likedSongsResult.total,
                        isLoading = false,
                        accountName = meResult.displayName.orEmpty(),
                        accountAvatarUrl = meResult.images.firstOrNull()?.url
                    )
                }
                syncImportedSpotifyPlaylists(availablePlaylists)
                schedulePeriodicPlaylistRefresh()
            } catch (e: Exception) {
                reportException(e)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Failed to fetch playlists"
                    )
                }
            }
        }
    }

    private fun schedulePeriodicPlaylistRefresh() {
        if (periodicPlaylistSyncJob?.isActive == true) return
        // Keep imported Spotify lists in step while Kord remains running. The refresh
        // is network-only and does not block playback or foreground UI.
        periodicPlaylistSyncJob = applicationScope.launch(Dispatchers.IO) {
            while (true) {
                delay(6 * 60 * 60_000L)
                try {
                    ensureAuthenticated()
                    val refreshed = mutableListOf<SpotifyPlaylist>()
                    var offset = 0
                    val limit = 50
                    val visitedOffsets = mutableSetOf<Int>()
                    while (visitedOffsets.add(offset)) {
                        val page = spotifyCallWithTokenRetry {
                            Spotify.myPlaylists(limit = limit, offset = offset).getOrThrow()
                        }
                        if (page.items.isEmpty()) break
                        refreshed.addAll(page.items)
                        val nextOffset = offset + page.items.size
                        if (nextOffset <= offset) break
                        offset = nextOffset
                        if (page.total > 0 && offset >= page.total) break
                    }
                    val available = refreshed.distinctBy { it.id }
                    _uiState.update { it.copy(playlists = available) }
                    syncImportedSpotifyPlaylists(available)
                } catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    reportException(error)
                }
            }
        }
    }

    private suspend fun syncImportedSpotifyPlaylists(remotePlaylists: List<SpotifyPlaylist>) {
        if (importJob?.isActive == true) return
        val importedPlaylists = database.playlists(PlaylistSortType.CREATE_DATE, descending = false).first()
            .filter { it.playlist.id.startsWith("SPOTIFY_PLAYLIST_") }
        if (importedPlaylists.isEmpty()) return

        val remoteById = remotePlaylists.associateBy { it.id }
        val prefs = context.getSharedPreferences("kord_spotify_playlist_sync", Context.MODE_PRIVATE)
        val changedIds = mutableListOf<String>()
        for (local in importedPlaylists) {
            val localId = local.playlist.id
            val playlistId = localId.removePrefix("SPOTIFY_PLAYLIST_")
            val remote = remoteById[playlistId]
            if (remote == null) {
                // The source playlist was deleted or removed from the Spotify library.
                // Remove only the imported Spotify mirror, never user-created/local lists.
                database.withTransaction {
                    clearPlaylist(localId)
                    delete(local.playlist)
                }
                prefs.edit().remove(localId).apply()
                continue
            }
            val (_, currentSignature) = fetchPlaylistTracks(playlistId)
            val tracksChanged = prefs.getString(localId, null) != currentSignature
            val metadataChanged = local.playlist.name != remote.name ||
                local.playlist.thumbnailUrl != SpotifyMapper.getPlaylistThumbnail(remote)
            if (tracksChanged || metadataChanged) changedIds += playlistId
        }
        if (changedIds.isNotEmpty()) startImport(changedIds)
    }

    /**
     * Loads Spotify's official Global Top 50 playlist for the Explore trends shelf.
     * Spotify tracks are resolved to playable YouTube Music items, matching the
     * app's existing cross-service import strategy.
     */
    fun loadGlobalTopSongs(forceRefresh: Boolean = false) {
        if (spotifyChartsJob?.isActive == true) return
        if (!forceRefresh && spotifyGlobalTopSongs.value.isNotEmpty() &&
            System.currentTimeMillis() - spotifyChartsFetchedAt < spotifyChartsRefreshIntervalMs
        ) return
        spotifyChartsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                ensureAuthenticated()
                val page = spotifyCallWithTokenRetry {
                    Spotify.playlistTracks(
                        playlistId = "37i9dQZEVXbMDoHDwVN2tF",
                        limit = 15,
                        offset = 0,
                    ).getOrThrow()
                }
                val tracks = page.items.mapNotNull { it.track }
                val semaphore = Semaphore(3)
                val resolved = coroutineScope {
                    tracks.map { track ->
                        async {
                            semaphore.withPermit {
                                runCatching {
                                    val artist = track.artists.firstOrNull()?.name.orEmpty()
                                    val query = if (artist.isBlank()) track.name else "$artist ${track.name}"
                                    val candidates = YouTube.search(
                                        query = query,
                                        filter = SearchFilter.FILTER_SONG,
                                    ).getOrNull()?.items
                                        ?.filterIsInstance<SongItem>()
                                        ?.distinctBy { it.id }
                                        .orEmpty()
                                    candidates.maxByOrNull { candidate ->
                                        SpotifyMapper.matchScore(
                                            spotifyTitle = track.name,
                                            spotifyArtist = track.artists.joinToString(" ") { it.name },
                                            spotifyDurationMs = track.durationMs,
                                            candidateTitle = candidate.title,
                                            candidateArtist = candidate.artists.joinToString(" ") { it.name },
                                            candidateDurationSec = candidate.duration,
                                        )
                                    }
                                }.getOrNull()
                            }
                        }
                    }.awaitAll()
                }
                val freshSongs = resolved.filterNotNull().distinctBy { it.id }
                if (freshSongs.isNotEmpty()) {
                    spotifyGlobalTopSongs.value = freshSongs
                    spotifyChartsFetchedAt = System.currentTimeMillis()
                }
            } catch (error: Exception) {
                if (error !is kotlinx.coroutines.CancellationException) reportException(error)
            }
        }
    }

    fun loadHomeFeed() {
        if (homeFeedJob?.isActive == true) return
        homeFeedJob = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isHomeFeedLoading = true, homeFeedErrorMessage = null) }
            try {
                var session = ensureAuthenticated()
                if (session.clientId.isNullOrBlank()) {
                    session = refreshWithCookies(session.spDc, session.spKey.orEmpty())
                }

                val language = Locale.getDefault().toLanguageTag().ifBlank { "en" }
                val shelves = try {
                    Spotify.homeFeed(
                        clientId = session.clientId.orEmpty(),
                        timeZone = ZoneId.systemDefault().id,
                        language = language,
                    ).getOrThrow()
                } catch (error: Exception) {
                    if ((error as? Spotify.SpotifyException)?.statusCode != 401) throw error
                    session = refreshWithCookies(session.spDc, session.spKey.orEmpty())
                    Spotify.homeFeed(
                        clientId = session.clientId.orEmpty(),
                        timeZone = ZoneId.systemDefault().id,
                        language = language,
                    ).getOrThrow()
                }

                val playlistShelves = shelves.mapNotNull { shelf ->
                    val playlists = shelf.items.filter { it.type == SpotifyHomeItemType.PLAYLIST }.distinctBy { it.uri }
                    shelf.copy(items = playlists).takeIf { playlists.isNotEmpty() }
                }
                _uiState.update {
                    it.copy(
                        homeShelves = playlistShelves,
                        isHomeFeedLoading = false,
                        homeFeedErrorMessage = null,
                    )
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    reportException(e)
                    _uiState.update {
                        it.copy(
                            isHomeFeedLoading = false,
                            homeFeedErrorMessage = e.message ?: "Failed to load Spotify recommendations",
                        )
                    }
                }
            }
        }
    }

    fun importHomePlaylist(item: SpotifyHomeItem) {
        val playlistId = item.playlistId ?: return
        startImport(listOf(playlistId))
    }

    fun logout() {
        homeFeedJob?.cancel()
        homeFeedJob = null
        viewModelScope.launch(Dispatchers.IO) {
            SpotifyAuth.clearWebSession()
            context.dataStore.edit { prefs ->
                prefs.remove(SpotifySessionKey)
            }
            Spotify.accessToken = null
            Spotify.clientId = ""
            _uiState.update {
                SpotifyImportUiState(
                    isAuthenticated = false,
                    isLoading = false
                )
            }
        }
    }

    private suspend fun <T> spotifyCallWithTokenRetry(block: suspend () -> T): T =
        runCatching { block() }
            .getOrElse { error ->
                if ((error as? Spotify.SpotifyException)?.statusCode != 401) {
                    throw error
                }
                ensureAuthenticated(forceRefresh = true)
                block()
            }

    suspend fun fetchPlaylistTracks(playlistId: String): Pair<List<Song>, String> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<SpotifyTrack>()
        var offset = 0
        val limit = 100
        val visitedOffsets = mutableSetOf<Int>()
        while (visitedOffsets.add(offset)) {
            val page = spotifyCallWithTokenRetry {
                Spotify.playlistTracks(playlistId, limit = limit, offset = offset).getOrThrow()
            }
            if (page.items.isEmpty()) break
            tracks.addAll(page.items.mapNotNull { it.track })
            val nextOffset = offset + page.items.size
            if (nextOffset <= offset) break
            offset = nextOffset
            // Some responses omit totalCount. Continue until an empty page in that case.
            if (page.total > 0 && offset >= page.total) break
        }

        val signatureInput = tracks.mapIndexed { index, track ->
            "$index:${track.uri ?: track.id}"
        }.joinToString("|")
        val signature = MessageDigest.getInstance("SHA-256")
            .digest(signatureInput.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val songs = tracks.map { track ->
            Song(
                song = SongEntity(
                    id = "",
                    title = track.name,
                    duration = track.durationMs / 1000,
                    thumbnailUrl = SpotifyMapper.getTrackThumbnail(track),
                ),
                artists = track.artists.map { ArtistEntity(id = "", name = it.name) },
            )
        }
        songs to signature
    }

    suspend fun fetchLikedSongsTracks(): List<Song> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<SpotifyTrack>()
        var offset = 0
        val limit = 50
        while (true) {
            val page = spotifyCallWithTokenRetry {
                Spotify.likedSongs(limit = limit, offset = offset).getOrThrow()
            }
            if (page.items.isEmpty()) break
            tracks.addAll(page.items.map { it.track })
            val nextOffset = offset + page.items.size
            if (nextOffset <= offset) break
            offset = nextOffset
            if (page.total > 0 && offset >= page.total) break
        }

        return@withContext tracks.map { track ->
            Song(
                song = SongEntity(
                    id = "",
                    title = track.name,
                    duration = track.durationMs / 1000,
                    thumbnailUrl = SpotifyMapper.getTrackThumbnail(track),
                ),
                artists = track.artists.map { ArtistEntity(id = "", name = it.name) },
            )
        }
    }

    private suspend fun loadImportData(id: String): PlaylistImportData? {
        if (id == "liked_songs") {
            return PlaylistImportData(
                title = context.getString(R.string.spotify_liked_songs),
                songs = fetchLikedSongsTracks(),
                localPlaylistId = "SPOTIFY_LIKED_SONGS",
                thumbnailUrl = null,
            )
        }

        val playlist = _uiState.value.playlists.firstOrNull { it.id == id }
            ?: _uiState.value.homeShelves.asSequence()
                .flatMap { it.items.asSequence() }
                .firstOrNull { it.playlistId == id }
                ?.asSpotifyPlaylist()
            ?: return null
        val (songs, signature) = fetchPlaylistTracks(playlist.id)
        return PlaylistImportData(
            title = playlist.name,
            songs = songs,
            localPlaylistId = "SPOTIFY_PLAYLIST_${playlist.id}",
            thumbnailUrl = SpotifyMapper.getPlaylistThumbnail(playlist),
            sourceSignature = signature,
        )
    }

    private suspend fun matchSongs(
        importData: PlaylistImportData,
        totalSongs: Int,
        playlistIndex: Int,
        totalPlaylists: Int,
    ): List<MediaMetadata> = coroutineScope {
        val completedCount = AtomicInteger(0)
        val semaphore = Semaphore(4)

        importData.songs.map { song ->
            async {
                semaphore.withPermit {
                    var matchedSong: MediaMetadata? = null
                    try {
                        val artist = song.artists.firstOrNull()?.name.orEmpty()
                        val query = if (artist.isEmpty()) song.title else "$artist ${song.title}"
                        val searchResult = YouTube.search(
                            query = query,
                            filter = SearchFilter.FILTER_SONG,
                        ).getOrNull()
                        val candidates = searchResult?.items
                            ?.filterIsInstance<SongItem>()
                            ?.distinctBy { it.id }
                            .orEmpty()
                        val bestMatch = candidates.maxByOrNull { candidate ->
                            SpotifyMapper.matchScore(
                                spotifyTitle = song.title,
                                spotifyArtist = song.artists.joinToString(" ") { it.name },
                                spotifyDurationMs = song.song.duration * 1000,
                                candidateTitle = candidate.title,
                                candidateArtist = candidate.artists.joinToString(" ") { it.name },
                                candidateDurationSec = candidate.duration,
                            )
                        }
                        matchedSong = bestMatch?.toMediaMetadata()
                    } catch (e: Exception) {
                        reportException(e)
                    } finally {
                        val completed = completedCount.incrementAndGet()
                        val percent = completed.toFloat() / totalSongs
                        val progress = SpotifyImportProgress(
                            playlistName = importData.title,
                            currentSongIndex = completed,
                            totalSongs = totalSongs,
                            percent = percent,
                            currentPlaylistIndex = playlistIndex,
                            totalPlaylists = totalPlaylists,
                            overallPercent = ((playlistIndex - 1) + percent) / totalPlaylists,
                        )
                        _importProgress.value = progress
                        SpotifyImportNotificationService.update(
                            context,
                            "Importing playlist $playlistIndex of $totalPlaylists",
                            "${progress.playlistName} • ${progress.currentSongIndex}/${progress.totalSongs} songs",
                            (progress.overallPercent * 100).toInt(),
                        )
                    }
                    matchedSong
                }
            }
        }.awaitAll().filterNotNull()
    }

    fun startImport(selectedIds: List<String>) {
        importJob?.cancel()
        if (selectedIds.isEmpty()) return
        importJob = applicationScope.launch(Dispatchers.IO) {
            _importProgress.update { null }
            SpotifyImportNotificationService.start(context)

            try {
                for ((index, id) in selectedIds.withIndex()) {
                    val playlistIndex = index + 1
                    val totalPlaylists = selectedIds.size
                    val importData = loadImportData(id) ?: continue

                    val totalSongs = importData.songs.size
                    if (totalSongs == 0) {
                        database.withTransaction {
                            val now = LocalDateTime.now()
                            saveImportedPlaylistHeader(importData, now)
                            clearPlaylist(importData.localPlaylistId)
                        }

                        val progress = SpotifyImportProgress(
                            playlistName = importData.title,
                            currentSongIndex = 0,
                            totalSongs = 0,
                            percent = 1.0f,
                            currentPlaylistIndex = playlistIndex,
                            totalPlaylists = totalPlaylists,
                            overallPercent = playlistIndex.toFloat() / totalPlaylists,
                        )
                        _importProgress.value = progress
                        SpotifyImportNotificationService.update(
                            context,
                            "Importing playlist $playlistIndex of $totalPlaylists",
                            "${progress.playlistName} • complete",
                            (progress.overallPercent * 100).toInt(),
                        )
                        continue
                    }

                    val initialProgress = SpotifyImportProgress(
                        playlistName = importData.title,
                        currentSongIndex = 0,
                        totalSongs = totalSongs,
                        percent = 0.0f,
                        currentPlaylistIndex = playlistIndex,
                        totalPlaylists = totalPlaylists,
                        overallPercent = (playlistIndex - 1).toFloat() / totalPlaylists,
                    )
                    _importProgress.value = initialProgress
                    SpotifyImportNotificationService.update(
                        context,
                        "Importing playlist $playlistIndex of $totalPlaylists",
                        "${initialProgress.playlistName} • preparing songs…",
                        (initialProgress.overallPercent * 100).toInt(),
                    )

                    val matchedMedia = matchSongs(importData, totalSongs, playlistIndex, totalPlaylists)

                    database.withTransaction {
                        val now = LocalDateTime.now()
                        val entity = saveImportedPlaylistHeader(importData, now)

                        matchedMedia.forEach { metadata ->
                            insert(metadata)
                        }

                        clearPlaylist(importData.localPlaylistId)
                        matchedMedia.forEachIndexed { index, metadata ->
                            insert(
                                PlaylistSongMap(
                                    playlistId = importData.localPlaylistId,
                                    songId = metadata.id,
                                    position = index,
                                    setVideoId = metadata.setVideoId,
                                )
                            )
                        }
                        update(entity.copy(lastUpdateTime = now))
                    }
                    importData.sourceSignature?.let { signature ->
                        context.getSharedPreferences("kord_spotify_playlist_sync", Context.MODE_PRIVATE)
                            .edit().putString(importData.localPlaylistId, signature).apply()
                    }
                    // Spotify imports stay as Spotify playlists; do not upload them to YouTube.
                }
                _importProgress.update { old ->
                    old?.copy(isFinished = true, overallPercent = 1f) ?: SpotifyImportProgress(
                        playlistName = "",
                        currentSongIndex = 0,
                        totalSongs = 0,
                        percent = 1.0f,
                        isFinished = true,
                        currentPlaylistIndex = selectedIds.size,
                        totalPlaylists = selectedIds.size,
                        overallPercent = 1f,
                    )
                }
                SpotifyImportNotificationService.finish(context, success = true)
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    reportException(e)
                    _uiState.update { it.copy(errorMessage = e.message ?: "Failed to import playlists") }
                    SpotifyImportNotificationService.finish(
                        context,
                        success = false,
                        detail = e.message ?: "Failed to import playlists",
                    )
                }
            } finally {
                if (_importProgress.value?.isFinished != true) {
                    _importProgress.update { null }
                }
            }
        }
    }

    fun cancelImport() {
        importJob?.cancel()
        importJob = null
        SpotifyImportNotificationService.stop(context)
        _importProgress.update { null }
    }

    fun dismissImportProgress() {
        _importProgress.update { null }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}

private fun SpotifyHomeItem.asSpotifyPlaylist(): SpotifyPlaylist = SpotifyPlaylist(
    id = playlistId.orEmpty(),
    name = title,
    images = artworkUrl?.let { listOf(SpotifyImage(url = it)) }.orEmpty(),
    uri = uri,
)

private suspend fun MusicDatabase.saveImportedPlaylistHeader(
    importData: PlaylistImportData,
    updatedAt: LocalDateTime,
): PlaylistEntity {
    val existing = playlist(importData.localPlaylistId).first()
    val entity = existing?.playlist?.copy(
        name = importData.title,
        bookmarkedAt = existing.playlist.bookmarkedAt ?: updatedAt,
        lastUpdateTime = updatedAt,
        thumbnailUrl = importData.thumbnailUrl,
        browseId = null,
        isLocal = false,
        isEditable = true,
    ) ?: PlaylistEntity(
        id = importData.localPlaylistId,
        name = importData.title,
        bookmarkedAt = updatedAt,
        lastUpdateTime = updatedAt,
        thumbnailUrl = importData.thumbnailUrl,
        browseId = null,
        isLocal = false,
        isEditable = true,
    )

    if (existing == null) insert(entity) else update(entity)
    return entity
}
