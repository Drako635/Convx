package com.music.innertube.mappers

import com.music.innertube.InnerTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.Artist
import com.music.innertube.models.MusicResponsiveListItemRenderer
import com.music.innertube.models.MusicTwoRowItemRenderer
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
import com.music.innertube.models.YouTubeClient.Companion.WEB_REMIX
import com.music.innertube.models.getContinuation
import com.music.innertube.models.oddElements
import com.music.innertube.models.response.BrowseResponse
import com.music.innertube.pages.ChartsPage
import io.ktor.client.call.body
import kotlinx.serialization.json.Json

internal object ChartsMapper {
    suspend fun getChartsPage(innerTube: InnerTube, continuation: String?): Result<ChartsPage> = runCatching {
        val response = innerTube.browse(
            client = WEB_REMIX,
            browseId = "FEmusic_charts",
            params = "ggMGCgQIgAQ%3D",
            continuation = continuation
        ).body<BrowseResponse>()

        val sections = mutableListOf<ChartsPage.ChartSection>()

        // Charts may arrive as single-column tabs, two-column tabs, or a
        // root section list depending on the YouTube Music client response.
        val sectionContents = buildList {
            // Depending on the active YouTube Music client, charts can be nested
            // under a tab. Read every returned tab, not only the first one: some
            // accounts/locales put Trending in a later tab.
            response.contents?.singleColumnBrowseResultsRenderer?.tabs.orEmpty().forEach { tab ->
                tab?.tabRenderer?.content?.sectionListRenderer?.contents?.let(::addAll)
            }
            response.contents?.twoColumnBrowseResultsRenderer?.tabs.orEmpty().forEach { tab ->
                tab?.tabRenderer?.content?.sectionListRenderer?.contents?.let(::addAll)
            }
            response.contents?.sectionListRenderer?.contents?.let(::addAll)
        }

        sectionContents.forEach { content ->

            content.musicCarouselShelfRenderer?.let { renderer ->
                val title = renderer.header?.musicCarouselShelfBasicHeaderRenderer?.title?.runs?.firstOrNull()?.text
                    ?: return@forEach

                val items = renderer.contents.mapNotNull { item ->
                    when {
                        item.musicResponsiveListItemRenderer != null ->
                            convertToChartItem(item.musicResponsiveListItemRenderer)
                        item.musicTwoRowItemRenderer != null ->
                            convertMusicTwoRowItem(item.musicTwoRowItemRenderer)
                        else -> null
                    }
                }

                if (items.isNotEmpty()) {
                    sections.add(
                        ChartsPage.ChartSection(
                            title = title,
                            items = items,
                            chartType = determineChartType(title)
                        )
                    )
                }
            }

            // The Trending chart is commonly delivered as a musicShelfRenderer,
            // not a carousel. Ignoring this renderer made the entire YouTube Trends
            // shelf disappear even though the response contained chart songs.
            content.musicShelfRenderer?.let { renderer ->
                val title = renderer.title?.runs?.firstOrNull()?.text
                    ?: "Trending"
                val items = renderer.contents.orEmpty().mapNotNull { item ->
                    item.musicResponsiveListItemRenderer?.let(::convertToChartItem)
                }
                if (items.isNotEmpty()) {
                    sections.add(
                        ChartsPage.ChartSection(
                            title = title,
                            items = items,
                            chartType = determineChartType(title),
                        )
                    )
                }
            }

            content.gridRenderer?.let { renderer ->
                val title = renderer.header?.gridHeaderRenderer?.title?.runs?.firstOrNull()?.text
                    ?: return@let

                val items = renderer.items.mapNotNull { item ->
                    item.musicTwoRowItemRenderer?.let { renderer ->
                        convertMusicTwoRowItem(renderer)
                    }
                }

                if (items.isNotEmpty()) {
                    sections.add(
                        ChartsPage.ChartSection(
                            title = title,
                            items = items,
                            chartType = ChartsPage.ChartType.NEW_RELEASES
                        )
                    )
                }
            }
        }

        ChartsPage(
            sections = sections,
            continuation = response.continuationContents?.sectionListContinuation?.continuations?.getContinuation()
        )
    }

    private fun determineChartType(title: String): ChartsPage.ChartType {
        val normalized = title.lowercase()
        return when {
            listOf("trending", "tendencias", "en tendencia", "tendance", "tendenze", "trending now")
                .any(normalized::contains) -> ChartsPage.ChartType.TRENDING
            listOf("top", "charts", "éxitos", "exitos", "más populares", "mas populares", "popular")
                .any(normalized::contains) -> ChartsPage.ChartType.TOP
            else -> ChartsPage.ChartType.GENRE
        }
    }

    private fun convertToChartItem(renderer: MusicResponsiveListItemRenderer): YTItem? {
        return try {
            when {
                renderer.flexColumns.size >= 2 && renderer.playlistItemData?.videoId != null -> {
                    val firstColumn = renderer.flexColumns.getOrNull(0)
                        ?.musicResponsiveListItemFlexColumnRenderer
                        ?.text ?: return null

                    val secondColumn = renderer.flexColumns.getOrNull(1)
                        ?.musicResponsiveListItemFlexColumnRenderer
                        ?.text ?: return null

                    val titleRun = firstColumn.runs?.firstOrNull() ?: return null
                    val title = titleRun.text.takeIf { it.isNotBlank() } ?: return null

                    val artists = secondColumn.runs?.mapNotNull { run ->
                        run.text.takeIf { it.isNotBlank() }?.let { name ->
                            Artist(
                                name = name,
                                id = run.navigationEndpoint?.browseEndpoint?.browseId
                            )
                        }
                    } ?: emptyList()

                    val thirdColumn = renderer.flexColumns.getOrNull(2)
                        ?.musicResponsiveListItemFlexColumnRenderer
                        ?.text

                    SongItem(
                        id = renderer.playlistItemData.videoId,
                        title = title,
                        artists = artists,
                        thumbnail = renderer.thumbnail?.musicThumbnailRenderer?.getThumbnailUrl() ?: return null,
                        musicVideoType = renderer.musicVideoType,
                        explicit = renderer.badges?.any {
                            it.musicInlineBadgeRenderer?.icon?.iconType == "MUSIC_EXPLICIT_BADGE"
                        } == true,
                        chartPosition = thirdColumn?.runs?.firstOrNull()?.text?.toIntOrNull(),
                        chartChange = thirdColumn?.runs?.getOrNull(1)?.text
                    )
                }
                else -> null
            }
        } catch (e: Exception) {
            println("Error converting chart item: ${e.message}\n${Json.encodeToString(renderer)}")
            null
        }
    }

    private fun convertMusicTwoRowItem(renderer: MusicTwoRowItemRenderer): YTItem? {
        return try {
            when {
                renderer.isSong -> {
                    val subtitle = renderer.subtitle?.runs ?: return null
                    SongItem(
                        id = renderer.navigationEndpoint.watchEndpoint?.videoId ?: return null,
                        title = renderer.title.runs?.firstOrNull()?.text ?: return null,
                        artists = subtitle.mapNotNull {
                            it.navigationEndpoint?.browseEndpoint?.browseId?.let { id ->
                                Artist(name = it.text, id = id)
                            }
                        },
                        thumbnail = renderer.thumbnailRenderer.musicThumbnailRenderer?.getThumbnailUrl() ?: return null,
                        musicVideoType = renderer.musicVideoType,
                        explicit = renderer.subtitleBadges?.any {
                            it.musicInlineBadgeRenderer?.icon?.iconType == "MUSIC_EXPLICIT_BADGE"
                        } == true
                    )
                }
                renderer.isAlbum -> {
                    AlbumItem(
                        browseId = renderer.navigationEndpoint.browseEndpoint?.browseId ?: return null,
                        playlistId = renderer.thumbnailOverlay?.musicItemThumbnailOverlayRenderer?.content
                            ?.musicPlayButtonRenderer?.playNavigationEndpoint
                            ?.watchPlaylistEndpoint?.playlistId ?: return null,
                        title = renderer.title.runs?.firstOrNull()?.text ?: return null,
                        artists = renderer.subtitle?.runs?.oddElements()?.drop(1)?.mapNotNull {
                            it.navigationEndpoint?.browseEndpoint?.browseId?.let { id ->
                                Artist(name = it.text, id = id)
                            }
                        },
                        year = renderer.subtitle?.runs?.lastOrNull()?.text?.toIntOrNull(),
                        thumbnail = renderer.thumbnailRenderer.musicThumbnailRenderer?.getThumbnailUrl() ?: return null,
                        explicit = renderer.subtitleBadges?.any {
                            it.musicInlineBadgeRenderer?.icon?.iconType == "MUSIC_EXPLICIT_BADGE"
                        } == true
                    )
                }
                else -> null
            }
        } catch (e: Exception) {
            println("Error converting two row item: ${e.message}\n${Json.encodeToString(renderer)}")
            null
        }
    }
}
