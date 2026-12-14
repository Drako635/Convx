package com.convx.music.ai

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.convx.music.playback.MusicService
import com.convx.music.extensions.toMediaItem
import com.convx.music.db.MusicDatabase
import com.convx.music.constants.InnerTubeCookieKey
import com.convx.music.constants.SpotifySessionKey
import com.convx.music.utils.dataStore
import com.convx.music.utils.get
import com.music.innertube.SearchFilter
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Executes explicit playback commands from Kord AI through the app's MediaSession.
 * MediaSession command availability remains authoritative (including room/guest restrictions).
 */
class KordAiPlaybackActions(context: Context, private val database: MusicDatabase) {
    private val appContext = context.applicationContext

    private sealed interface Command {
        data object Play : Command
        data object Pause : Command
        data object Next : Command
        data object Previous : Command
        data class PlaySong(val query: String) : Command
    }

    suspend fun execute(rawText: String): String? {
        val command = parse(rawText) ?: return null
        return try {
            when (command) {
                is Command.PlaySong -> {
                    val mediaItem = withContext(Dispatchers.IO) {
                        val localSong = database.allSearchableSongs().first()
                            .firstOrNull {
                                it.song.isLocal &&
                                    (it.song.title.contains(command.query, true) ||
                                        it.artists.any { artist -> artist.name.contains(command.query, true) })
                            }
                        if (localSong != null) return@withContext localSong.toMediaItem()

                        val youtubeCookie = appContext.dataStore.get(InnerTubeCookieKey, "")
                        val spotifySession = appContext.dataStore.get(SpotifySessionKey, "")
                        val hasLinkedAccount =
                            youtubeCookie.split(';').any { it.trim().startsWith("SAPISID=") } ||
                                spotifySession.isNotBlank()
                        if (!hasLinkedAccount) return@withContext null

                        YouTube.search(command.query, SearchFilter.FILTER_SONG).getOrNull()
                            ?.items?.filterIsInstance<SongItem>()?.firstOrNull()?.toMediaItem()
                    } ?: return "No encontré esa canción en tu música local. Para buscar fuera de la biblioteca, primero vinculá una cuenta musical."
                    withController { controller ->
                        if (!controller.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) {
                            "Ahora mismo no tengo permiso para cambiar la canción en esta sesión."
                        } else if (!controller.isCommandAvailable(Player.COMMAND_PREPARE)) {
                            "La sesión actual no permite preparar una canción nueva."
                        } else {
                            controller.setMediaItem(mediaItem)
                            controller.prepare()
                            controller.play()
                            "Reproduciendo ${mediaItem.mediaMetadata.title ?: "la canción elegida"}."
                        }
                    }
                }
                Command.Play -> withController { controller ->
                    if (!controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
                        "No puedo reanudar la reproducción en esta sesión."
                    } else {
                        controller.play()
                        "Reanudé la reproducción."
                    }
                }
                Command.Pause -> withController { controller ->
                    if (!controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
                        "No puedo pausar la reproducción en esta sesión."
                    } else {
                        controller.pause()
                        "Pausé la música."
                    }
                }
                Command.Next -> withController { controller ->
                    if (!controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
                        "No hay una canción siguiente disponible."
                    } else {
                        controller.seekToNextMediaItem()
                        "Pasé a la siguiente canción."
                    }
                }
                Command.Previous -> withController { controller ->
                    if (!controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
                        "No hay una canción anterior disponible."
                    } else {
                        controller.seekToPreviousMediaItem()
                        "Volví a la canción anterior."
                    }
                }
            }
        } catch (error: Exception) {
            "No pude ejecutar ese control de reproducción: ${error.message ?: "error de conexión"}."
        }
    }

    private suspend fun withController(block: (MediaController) -> String): String =
        withContext(Dispatchers.Main.immediate) {
            val token = SessionToken(appContext, ComponentName(appContext, MusicService::class.java))
            val future = MediaController.Builder(appContext, token).buildAsync()
            val controller = suspendCancellableCoroutine { continuation ->
                future.addListener({
                    if (!continuation.isActive) return@addListener
                    try {
                        continuation.resume(future.get())
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                    }
                }, ContextCompat.getMainExecutor(appContext))
                continuation.invokeOnCancellation { future.cancel(true) }
            }
            try {
                block(controller)
            } finally {
                controller.release()
            }
        }

    private fun parse(rawText: String): Command? {
        val text = rawText.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
            .removePrefix("kord, ").removePrefix("kord ")
        if (Regex("^(pausa(r)?|pausá|deten(e|é)|pará|para)( la música| la reproduccion| la reproducción)?[.! ]*$").matches(text)) {
            return Command.Pause
        }
        if (Regex("^(reanuda(r)?|reanudá|seguí|segui|continua(r)?|continuá|reproduce|reproducí)( la música| la reproduccion| la reproducción)?[.! ]*$").matches(text)) {
            return Command.Play
        }
        if (Regex("^(siguiente|próxima|proxima|siguiente canción|próxima canción|proxima cancion|pasá a la siguiente|pasa a la siguiente)[.! ]*$").matches(text)) {
            return Command.Next
        }
        if (Regex("^(anterior|canción anterior|cancion anterior|volvé a la anterior|volve a la anterior)[.! ]*$").matches(text)) {
            return Command.Previous
        }
        val playMatch = Regex("^(?:reproducí|reproduce|poné|pone|escuchá|escucha|quiero escuchar|buscá y reproducí|busca y reproduce)\\s+(.+)$").find(text)
        val query = playMatch?.groupValues?.getOrNull(1)?.trim()?.trimEnd('.', '!', '?')
            ?.takeIf { it.length >= 2 }
        return query?.let(Command::PlaySong)
    }
}
