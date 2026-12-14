/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback.queues

import androidx.media3.common.MediaItem
import com.convx.music.extensions.toMediaItem
import com.convx.music.models.toMediaMetadata
import com.music.innertube.models.SongItem
import com.music.innertube.models.WatchEndpoint
import com.music.innertube.models.YTItem

/**
 * Keeps the songs returned for the user's search first, then extends the queue
 * with YouTube's radio recommendations for the selected song. This avoids
 * stopping after a short search result page while preserving the exact result
 * order and selected item.
 */
fun searchResultQueue(
    song: SongItem,
    siblings: List<YTItem>,
    title: String? = null,
): Queue {
    val songs = siblings.filterIsInstance<SongItem>().distinctBy { it.id }
    val startIndex = songs.indexOfFirst { it.id == song.id }
    return if (songs.size > 1 && startIndex >= 0) {
        SearchResultsWithRadioQueue(
            title = title,
            initialItems = songs.map { it.toMediaItem() },
            startIndex = startIndex,
            seed = song,
        )
    } else {
        YouTubeQueue(WatchEndpoint(videoId = song.id), song.toMediaMetadata())
    }
}

private class SearchResultsWithRadioQueue(
    private val title: String?,
    private val initialItems: List<MediaItem>,
    private val startIndex: Int,
    seed: SongItem,
) : Queue {
    override val preloadItem = null
    private val radio = YouTubeQueue(
        WatchEndpoint(videoId = seed.id),
        seed.toMediaMetadata(),
    )
    private val seenIds = initialItems.mapTo(mutableSetOf()) { it.mediaId }
    private var radioInitialized = false

    override suspend fun getInitialStatus() =
        Queue.Status(title, initialItems, startIndex)

    override fun hasNextPage(): Boolean =
        !radioInitialized || radio.hasNextPage()

    override suspend fun nextPage(): List<MediaItem> {
        // Prime the radio queue once; its first page contains the selected seed
        // and related tracks. Drop anything already present in search results.
        repeat(4) {
            val page = if (!radioInitialized) {
                radioInitialized = true
                radio.getInitialStatus().items
            } else if (radio.hasNextPage()) {
                radio.nextPage()
            } else {
                emptyList()
            }
            val fresh = page.filter { seenIds.add(it.mediaId) }
            if (fresh.isNotEmpty()) return fresh
            if (!radio.hasNextPage()) return emptyList()
        }
        return emptyList()
    }
}
