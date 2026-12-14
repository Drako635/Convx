package com.convx.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.convx.music.ai.AiChatClient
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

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

                val heuristicOrder = candidates.withIndex()
                    .sortedWith(
                        compareByDescending<IndexedValue<SongItem>> { candidate ->
                            candidate.value.artists.count { it.name.trim().lowercase() in normalizedArtists }
                        }.thenBy { it.index }
                    )
                    .map { it.value }

                // AI refines the order from the current seed and available metadata.
                // A missing key, timeout, or invalid answer safely falls back to local ranking.
                val aiOrder = rankWithAi(seedId, seedArtists, candidates)
                val byId = candidates.associateBy { it.id }
                val ranked = aiOrder?.mapNotNull(byId::get)?.distinctBy { it.id }.orEmpty()
                val rankedIds = ranked.mapTo(mutableSetOf()) { it.id }
                _tracks.value = (ranked + heuristicOrder.filterNot { it.id in rankedIds }).take(24)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _hasError.value = true
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun rankWithAi(
        seedId: String,
        seedArtists: List<String>,
        candidates: List<SongItem>,
    ): List<String>? {
        if (candidates.size < 2) return null
        val candidatePayload = JSONArray()
        candidates.take(40).forEach { song ->
            candidatePayload.put(
                JSONObject()
                    .put("id", song.id)
                    .put("title", song.title)
                    .put("artists", JSONArray(song.artists.map { it.name }))
            )
        }
        val musicalMemory = com.convx.music.ai.AiMusicalMemory.load(context).take(6000)
        val prompt = """
            Sos el selector musical del IA DJ de Kord. Ordená candidatos para continuar la canción semilla.
            Priorizá similitud musical probable (género, estilo, época, energía y escena), no solo artistas iguales.
            Alterná artistas cuando haya opciones igualmente buenas, evitá elecciones obviamente ajenas y no inventes IDs.
            Devolvé exclusivamente un array JSON con los IDs existentes, del mejor al peor. No agregues explicación.
            Memoria musical y rechazos del usuario (respetalos; no recomiendes repetidamente lo rechazado):
            $musicalMemory
            Semilla: ${JSONObject().put("id", seedId).put("artists", JSONArray(seedArtists))}
            Candidatos: $candidatePayload
        """.trimIndent()

        val response = withTimeoutOrNull(12_000) {
            AiChatClient.complete(
                context = context.applicationContext,
                systemPrompt = "Sos un DJ musical experto. Respondé únicamente JSON válido.",
                userPrompt = prompt,
                onLog = { },
            )
        } ?: return null

        return runCatching {
            val start = response.indexOf('[')
            val end = response.lastIndexOf(']')
            if (start < 0 || end <= start) return@runCatching null
            val array = JSONArray(response.substring(start, end + 1))
            (0 until array.length())
                .mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
                .distinct()
                .filter { id -> candidates.any { it.id == id } }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
}
