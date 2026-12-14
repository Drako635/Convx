package com.convx.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convx.music.constants.HideExplicitKey
import com.convx.music.utils.dataStore
import com.convx.music.utils.get
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.music.innertube.models.WatchEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class RadioStationViewModel(
    private val context: Context,
) : ViewModel() {
    private val _tracks = MutableStateFlow<List<SongItem>?>(null)
    val tracks = _tracks.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _hasError = MutableStateFlow(false)
    val hasError = _hasError.asStateFlow()

    private var requestedSeedKey: String? = null
    private var loadJob: Job? = null

    fun load(seedId: String, seedArtists: List<String> = emptyList()) {
        val normalizedArtists = seedArtists.map { it.trim().lowercase() }.filter(String::isNotBlank).toSet()
        val seedKey = seedId + "|" + normalizedArtists.sorted().joinToString("|")
        if (seedKey == requestedSeedKey && (_tracks.value != null || _isLoading.value)) return
        requestedSeedKey = seedKey
        loadJob?.cancel()
        _tracks.value = null
        _hasError.value = false
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val next = YouTube.next(WatchEndpoint(videoId = seedId)).getOrThrow()
                // YouTube's radio queue and related shelf can contain different candidates.
                // Merge both sources, deduplicate, and put exact seed-artist matches first.
                val relatedTracks = next.relatedEndpoint?.let { endpoint ->
                    runCatching { YouTube.related(endpoint).getOrThrow().songs }.getOrDefault(emptyList())
                }.orEmpty()
                val hideExplicit = context.dataStore.get(HideExplicitKey, false)
                val candidates = (next.items + relatedTracks)
                    .asSequence()
                    .filterNot { it.id == seedId || it.isVideoSong }
                    .filter { !hideExplicit || !it.explicit }
                    .distinctBy { it.id }
                    .toList()
                _tracks.value = candidates.withIndex()
                    .sortedWith(
                        compareByDescending<IndexedValue<SongItem>> { candidate ->
                            candidate.value.artists.count { it.name.trim().lowercase() in normalizedArtists }
                        }.thenBy { it.index }
                    )
                    .take(24)
                    .map { it.value }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _hasError.value = true
            } finally {
                _isLoading.value = false
            }
        }
    }
}
