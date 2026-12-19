/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import com.convx.music.ui.ios.compat.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.navigation.NavController
import androidx.media3.exoplayer.offline.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.convx.music.LocalDownloadUtil
import com.convx.music.playback.DownloadTarget
import com.convx.music.playback.combinedDownloadState
import com.convx.music.playback.downloadSongs
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.music.innertube.utils.completed
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.WatchEndpoint
import com.convx.music.R
import com.convx.music.db.entities.Album
import com.convx.music.db.entities.Artist
import com.convx.music.db.entities.Song
import com.convx.music.library.PlaylistCardData
import com.convx.music.library.PlaylistDetail
import com.convx.music.library.LocalPlaylistSongDataSource
import com.convx.music.ui.utils.albumRoute
import com.convx.music.ui.utils.artistRoute
import com.convx.music.ui.utils.localPlaylistRoute
import com.convx.music.ui.utils.onlinePlaylistRoute
import com.convx.music.ui.menu.AlbumMenu
import com.convx.music.ui.menu.ArtistMenu
import com.convx.music.ui.menu.PlaylistMenu
import com.convx.music.ui.menu.YouTubePlaylistMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun LibraryArtistListItem(
    navController: NavController,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    artist: Artist,
    modifier: Modifier = Modifier,
    showIconOnly: Boolean = true,
) = ArtistListItem(
    artist = artist,
    showIconOnly = showIconOnly,
    trailingContent = {
        androidx.compose.material3.IconButton(
            onClick = {
                menuState.show {
                    ArtistMenu(
                        originalArtist = artist,
                        coroutineScope = coroutineScope,
                        onDismiss = menuState::dismiss
                    )
                }
            }
        ) {
            SymbolIcon(symbol = sf("ellipsis"), contentDescription = null)
        }
    },
    modifier = modifier
        .fillMaxWidth()
        .clickable {
            navController.navigate(artistRoute(artist.id, artist.thumbnailUrl))
        }
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryArtistGridItem(
    navController: NavController,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    artist: Artist,
    modifier: Modifier = Modifier,
    showIconOnly: Boolean = true,
) = ArtistGridItem(
    artist = artist,
    fillMaxWidth = true,
    showIconOnly = showIconOnly,
    modifier = modifier
        .fillMaxWidth()
        .combinedClickable(
            onClick = {
                navController.navigate(artistRoute(artist.id, artist.thumbnailUrl))
            },
            onLongClick = {
                menuState.show {
                    ArtistMenu(
                        originalArtist = artist,
                        coroutineScope = coroutineScope,
                        onDismiss = menuState::dismiss
                    )
                }
            }
        )
)

@Composable
fun LibraryAlbumListItem(
    modifier: Modifier = Modifier,
    navController: NavController,
    menuState: MenuState,
    album: Album,
    isActive: Boolean = false,
    isPlaying: Boolean = false,
    showIconOnly: Boolean = true,
) = AlbumListItem(
    album = album,
    isActive = isActive,
    isPlaying = isPlaying,
    showIconOnly = showIconOnly,
    trailingContent = {
        androidx.compose.material3.IconButton(
            onClick = {
                menuState.show {
                    AlbumMenu(
                        originalAlbum = album,
                        navController = navController,
                        onDismiss = menuState::dismiss
                    )
                }
            }
        ) {
            SymbolIcon(symbol = sf("ellipsis"), contentDescription = null)
        }
    },
    modifier = modifier
        .fillMaxWidth()
        .clickable {
            navController.navigate(albumRoute(album.id, album.thumbnailUrl))
        }
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryAlbumGridItem(
    modifier: Modifier = Modifier,
    navController: NavController,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    album: Album,
    isActive: Boolean = false,
    isPlaying: Boolean = false,
    showIconOnly: Boolean = true,
) = AlbumGridItem(
    album = album,
    isActive = isActive,
    isPlaying = isPlaying,
    coroutineScope = coroutineScope,
    fillMaxWidth = true,
    showIconOnly = showIconOnly,
    modifier = modifier
        .fillMaxWidth()
        .combinedClickable(
            onClick = {
                navController.navigate(albumRoute(album.id, album.thumbnailUrl))
            },
            onLongClick = {
                menuState.show {
                    AlbumMenu(
                        originalAlbum = album,
                        navController = navController,
                        onDismiss = menuState::dismiss
                    )
                }
            }
        )
)

@Composable
fun LibraryPlaylistListItem(
    navController: NavController,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    playlist: PlaylistCardData,
    loadPlaylist: suspend (String) -> PlaylistDetail?,
    modifier: Modifier = Modifier,
    showIconOnly: Boolean = true,
) {
    val openMenu = rememberLibraryPlaylistMenuAction(playlist, menuState, coroutineScope, loadPlaylist)
    val isRemoteOnly = !playlist.isEditable && playlist.songCount == 0 && playlist.remoteSongCount != 0

    PlaylistListItem(
        playlist = playlist,
        showIconOnly = showIconOnly,
        sharedArtworkId = if (isRemoteOnly) playlist.browseId else playlist.id,
        trailingContent = {
            if (playlist.browseId != null && !playlist.isEditable) {
                LibraryPlaylistDownloadAction(playlist)
            }
            androidx.compose.material3.IconButton(onClick = openMenu) {
                SymbolIcon(symbol = sf("ellipsis"), contentDescription = null)
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                if (isRemoteOnly) {
                    navController.navigate(
                        onlinePlaylistRoute(
                            playlist.browseId.orEmpty(),
                            playlist.name,
                            playlist.sourceThumbnailUrl,
                        ),
                    )
                } else {
                    navController.navigate(localPlaylistRoute(playlist.id, null))
                }
            },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryPlaylistGridItem(
    navController: NavController,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    playlist: PlaylistCardData,
    loadPlaylist: suspend (String) -> PlaylistDetail?,
    modifier: Modifier = Modifier,
    showIconOnly: Boolean = true,
) {
    val openMenu = rememberLibraryPlaylistMenuAction(playlist, menuState, coroutineScope, loadPlaylist)
    val isRemoteOnly = !playlist.isEditable && playlist.songCount == 0 && playlist.remoteSongCount != 0

    PlaylistGridItem(
        playlist = playlist,
        fillMaxWidth = true,
        showIconOnly = showIconOnly,
        sharedArtworkId = if (isRemoteOnly) playlist.browseId else playlist.id,
        badges = {
            if (playlist.browseId != null && !playlist.isEditable) {
                LibraryRemotePlaylistDownloadAction(playlist)
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {
                    if (isRemoteOnly) {
                        navController.navigate(
                            onlinePlaylistRoute(
                                playlist.browseId.orEmpty(),
                                playlist.name,
                                playlist.sourceThumbnailUrl,
                            ),
                        )
                    } else {
                        navController.navigate(localPlaylistRoute(playlist.id, null))
                    }
                },
                onLongClick = openMenu,
            ),
    )
}

@Composable
private fun LibraryPlaylistDownloadAction(playlist: PlaylistCardData) {
    // YouTube playlists are resolved from their complete remote track list; Spotify
    // imports and Kord-created playlists use the playlist tracks already stored in Room.
    val browseId = playlist.browseId
    if (browseId == null && playlist.songCount <= 0) return

    val context = LocalContext.current
    val downloadUtil = LocalDownloadUtil.current.get()
    val downloads by downloadUtil.downloads.collectAsStateWithLifecycle()
    val localSongDataSource = koinInject<LocalPlaylistSongDataSource>()
    var localSongs by remember(playlist.id) { mutableStateOf<List<Song>?>(null) }
    var remoteSongs by remember(browseId) { mutableStateOf<List<SongItem>?>(null) }
    var loading by remember(playlist.id, browseId) { mutableStateOf(true) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    suspend fun loadSongs() {
        loading = true
        try {
            if (browseId != null) {
                remoteSongs = withContext(Dispatchers.IO) {
                    YouTube.playlist(browseId).completed().getOrNull()?.songs.orEmpty()
                }
            } else {
                localSongs = localSongDataSource.loadSongs(playlist.id).map { it.song }
            }
        } finally {
            loading = false
        }
    }

    LaunchedEffect(playlist.id, browseId) {
        loadSongs()
    }

    val downloadState = when {
        browseId != null && remoteSongs != null ->
            combinedDownloadState(remoteSongs.orEmpty(), downloads) { it.id }
        browseId == null && localSongs != null ->
            combinedDownloadState(localSongs.orEmpty(), downloads) { it.id }
        else -> Download.STATE_STOPPED
    }
    val hasSongs = if (browseId != null) !remoteSongs.isNullOrEmpty() else !localSongs.isNullOrEmpty()
    val isComplete = hasSongs && downloadState == Download.STATE_COMPLETED
    val isDownloading = downloadState == Download.STATE_QUEUED ||
        downloadState == Download.STATE_DOWNLOADING ||
        downloadState == Download.STATE_RESTARTING

    androidx.compose.material3.IconButton(
        enabled = !loading && !isComplete && !isDownloading,
        onClick = {
            val targets = if (browseId != null) {
                remoteSongs.orEmpty().map { song ->
                    DownloadTarget(song.id, song.title, song.artists.firstOrNull()?.name, song.duration ?: 0)
                }
            } else {
                localSongs.orEmpty().map { song ->
                    DownloadTarget(song.id, song.title, song.artists.firstOrNull()?.name, song.song.duration)
                }
            }
            if (targets.isEmpty()) {
                scope.launch { loadSongs() }
            } else {
                downloadSongs(context, targets, downloads)
            }
        },
    ) {
        when {
            loading || isDownloading ->
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            isComplete ->
                SymbolIcon(
                    symbol = sf("checkmark.circle.fill"),
                    contentDescription = "Playlist descargada completa",
                    tint = androidx.compose.ui.graphics.Color(0xFF30D158),
                )
            else ->
                SymbolIcon(
                    symbol = sf("arrow.down.circle"),
                    contentDescription = "Descargar playlist completa",
                )
        }
    }
}

@Composable
internal fun rememberLibraryPlaylistMenuAction(
    playlist: PlaylistCardData,
    menuState: MenuState,
    coroutineScope: CoroutineScope,
    loadPlaylist: suspend (String) -> PlaylistDetail?,
): () -> Unit {
    return androidx.compose.runtime.remember(playlist.id, menuState, coroutineScope, loadPlaylist) {
        {
            coroutineScope.launch {
                // Keep the overflow menu usable even when its detail row is not cached.
                val detail = loadPlaylist(playlist.id) ?: PlaylistDetail(
                    id = playlist.id,
                    name = playlist.name,
                    artworkUrls = playlist.artworkUrls,
                    songCount = playlist.songCount,
                    remoteSongCount = playlist.remoteSongCount,
                    browseId = playlist.browseId,
                    sourceThumbnailUrl = playlist.sourceThumbnailUrl,
                    isEditable = playlist.isEditable,
                    isBookmarked = playlist.isBookmarked,
                    isLocal = playlist.isLocal,
                    pinnedAtEpochMillis = playlist.pinnedAtEpochMillis,
                    description = null,
                    playEndpointParams = null,
                    shuffleEndpointParams = null,
                    radioEndpointParams = null,
                )
                menuState.show { LibraryPlaylistMenuContent(detail, coroutineScope, menuState) }
            }
        }
    }
}

@Composable
internal fun LibraryPlaylistMenuContent(
    playlist: PlaylistDetail,
    coroutineScope: CoroutineScope,
    menuState: MenuState,
) {
    if (playlist.isEditable || playlist.songCount != 0) {
        PlaylistMenu(
            playlist = playlist,
            coroutineScope = coroutineScope,
            onDismiss = menuState::dismiss,
        )
    } else {
        playlist.browseId?.let { browseId ->
            YouTubePlaylistMenu(
                playlist = PlaylistItem(
                    id = browseId,
                    title = playlist.name,
                    author = null,
                    songCountText = null,
                    thumbnail = playlist.artworkUrls.getOrNull(0) ?: "",
                    playEndpoint = WatchEndpoint(
                        playlistId = browseId,
                        params = playlist.playEndpointParams,
                    ),
                    shuffleEndpoint = WatchEndpoint(
                        playlistId = browseId,
                        params = playlist.shuffleEndpointParams,
                    ),
                    radioEndpoint = WatchEndpoint(
                        playlistId = "RDAMPL$browseId",
                        params = playlist.radioEndpointParams,
                    ),
                    isEditable = false,
                ),
                coroutineScope = coroutineScope,
                onDismiss = menuState::dismiss,
            )
        }
    }
}
