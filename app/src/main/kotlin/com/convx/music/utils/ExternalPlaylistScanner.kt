/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Imports playlists indexed by Android MediaStore from shared storage only.
 * App-private Convx downloads are excluded by LocalAudioScanner and by path checks here.
 */
package com.convx.music.utils

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.convx.music.db.MusicDatabase
import com.convx.music.db.entities.PlaylistEntity
import com.convx.music.db.entities.PlaylistSongMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

object ExternalPlaylistScanner {
    private const val ID_PREFIX = "EXTERNAL_MEDIA_"

    /**
     * Reads only playlists exposed by Android's shared-storage MediaStore.
     * It never walks app-private folders, moves files, or deletes old library data.
     */
    suspend fun scan(context: Context, database: MusicDatabase): Int = withContext(Dispatchers.IO) {
        val localSongs = database.localSongsByNameAsc().first()
        val songIdsByVolumeAndMediaId = localSongs.mapNotNull { song ->
            val segments = android.net.Uri.parse(song.id).pathSegments
            val mediaId = segments.lastOrNull()?.toLongOrNull() ?: return@mapNotNull null
            val volume = segments.getOrNull(0) ?: return@mapNotNull null
            (volume to mediaId) to song.id
        }.toMap()

        val volumes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.getExternalVolumeNames(context).toList()
        } else {
            listOf("external")
        }
        var imported = 0

        for (volume in volumes) {
            val playlistsUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Playlists.getContentUri(volume)
            } else {
                MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI
            }
            val projection = arrayOf(
                MediaStore.Audio.Playlists._ID,
                MediaStore.Audio.Playlists.NAME,
                MediaStore.Audio.Playlists.DATA,
            )

            context.contentResolver.query(playlistsUri, projection, null, null, MediaStore.Audio.Playlists.NAME + " COLLATE NOCASE")?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Playlists._ID)
                val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.Audio.Playlists.NAME)
                val dataIndex = cursor.getColumnIndex(MediaStore.Audio.Playlists.DATA)

                while (cursor.moveToNext()) {
                    val mediaPlaylistId = cursor.getLong(idIndex)
                    val name = cursor.getString(nameIndex)?.trim().orEmpty().ifBlank { "Playlist local" }
                    val path = if (dataIndex >= 0) cursor.getString(dataIndex).orEmpty() else ""
                    val normalizedPath = path.replace('\\\\', '/').lowercase()
                    if (normalizedPath.contains("/android/data/") ||
                        normalizedPath.contains("/android/obb/") ||
                        normalizedPath.contains("/music/convx/") ||
                        normalizedPath.contains("/${DownloadExporter.FOLDER.lowercase()}/")
                    ) continue

                    val membersUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        MediaStore.Audio.Playlists.Members.getContentUri(volume, mediaPlaylistId)
                    } else {
                        MediaStore.Audio.Playlists.Members.getContentUri("external", mediaPlaylistId)
                    }
                    val members = mutableListOf<Pair<Int, String>>()
                    context.contentResolver.query(
                        membersUri,
                        arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID, MediaStore.Audio.Playlists.Members.PLAY_ORDER),
                        null,
                        null,
                        MediaStore.Audio.Playlists.Members.PLAY_ORDER,
                    )?.use { memberCursor ->
                        val audioIdIndex = memberCursor.getColumnIndexOrThrow(MediaStore.Audio.Playlists.Members.AUDIO_ID)
                        val orderIndex = memberCursor.getColumnIndexOrThrow(MediaStore.Audio.Playlists.Members.PLAY_ORDER)
                        while (memberCursor.moveToNext()) {
                            val audioId = memberCursor.getLong(audioIdIndex)
                            val songId = songIdsByVolumeAndMediaId[volume to audioId] ?: continue
                            members += memberCursor.getInt(orderIndex) to songId
                        }
                    }
                    val orderedSongIds = members.sortedBy { it.first }.map { it.second }.distinct()
                    if (orderedSongIds.isEmpty()) continue

                    val localId = ID_PREFIX + volume.hashCode().toUInt().toString(16) + "_" + mediaPlaylistId
                    val now = LocalDateTime.now()
                    val existing = database.playlist(localId).first()?.playlist
                    val firstSong = localSongs.firstOrNull { it.id == orderedSongIds.first() }
                    val entity = existing?.copy(
                        name = name,
                        lastUpdateTime = now,
                        thumbnailUrl = firstSong?.song?.thumbnailUrl,
                        isEditable = false,
                        isLocal = true,
                    ) ?: PlaylistEntity(
                        id = localId,
                        name = name,
                        createdAt = now,
                        lastUpdateTime = now,
                        bookmarkedAt = now,
                        thumbnailUrl = firstSong?.song?.thumbnailUrl,
                        isEditable = false,
                        isLocal = true,
                    )

                    database.withTransaction {
                        if (existing == null) insert(entity) else update(entity)
                        clearPlaylist(localId)
                        orderedSongIds.forEachIndexed { position, songId ->
                            insert(PlaylistSongMap(playlistId = localId, songId = songId, position = position))
                        }
                    }
                    imported++
                }
            }
        }
        imported
    }
}
