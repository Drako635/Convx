/**
 * Kord Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import com.convx.music.utils.YTPlayerUtils
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Copies completed audio downloads into Kord's private internal music directory.
 * Files in filesDir are not exposed through shared storage or MediaStore.
 */
object DownloadExporter {
    const val FOLDER = "music"

    class Package(
        val songId: String,
        val title: String,
        val artist: String,
        val album: String?,
        val audioMimeType: String?,
        val lyrics: String?,
        val coverUrl: String?,
        val video: YTPlayerUtils.VideoStream?,
    )

    fun export(context: Context, cache: Cache, pkg: Package): Uri? {
        val directory = File(context.filesDir, FOLDER)
        if (!directory.exists() && !directory.mkdirs()) {
            Timber.e("Could not create private music directory: %s", directory)
            return null
        }

        // The marker is harmless in private storage and also protects the folder
        // if it is ever exposed by a future file-sharing implementation.
        runCatching { File(directory, ".nomedia").createNewFile() }

        val mime = pkg.audioMimeType?.substringBefore(';')?.trim().orEmpty()
            .ifBlank { "audio/mp4" }
        val base = "${exportBaseName(pkg.artist, pkg.title)}-${pkg.songId.hashCode().toUInt().toString(16)}"
        val output = File(directory, "$base.${extensionFor(mime)}")
        val temporary = File(directory, "$base.${extensionFor(mime)}.part")

        return try {
            val source = CacheDataSource(cache, PlaceholderDataSource.INSTANCE)
            try {
                source.open(
                    DataSpec.Builder()
                        .setUri(pkg.songId.toUri())
                        .setKey(pkg.songId)
                        .build()
                )
                temporary.outputStream().buffered().use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = source.read(buffer, 0, buffer.size)
                        if (count == C.RESULT_END_OF_INPUT) break
                        if (count == 0) throw IOException("Download cache read made no progress")
                        stream.write(buffer, 0, count)
                    }
                    stream.flush()
                }
            } finally {
                source.close()
            }

            Files.move(
                temporary.toPath(),
                output.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )

            pkg.lyrics?.takeIf { it.isNotBlank() }?.let { text ->
                val lyricsFile = File(directory, "$base.lrc")
                lyricsFile.writeText(text, Charsets.UTF_8)
            }
            Uri.fromFile(output)
        } catch (error: Exception) {
            temporary.delete()
            Timber.e(error, "Private download copy failed for %s", pkg.title)
            null
        }
    }
}

private val invalidFileNameCharacters = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
private val coverSizeSuffix = Regex("=w\\d+-h\\d+[^/]*$")

internal fun exportBaseName(artist: String, title: String): String =
    listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ").ifBlank { "Untitled" }
        .replace(invalidFileNameCharacters, "_").trim().take(120)

internal fun extensionFor(mimeType: String): String {
    val mime = mimeType.lowercase()
    return when {
        "flac" in mime -> "flac"
        "opus" in mime -> "opus"
        "ogg" in mime -> "ogg"
        "wma" in mime -> "wma"
        "wav" in mime || "wave" in mime -> "wav"
        "aac" in mime -> "aac"
        "mpeg" in mime || "mp3" in mime -> "mp3"
        "webm" in mime -> "webm"
        "mp4" in mime || "m4a" in mime -> "m4a"
        else -> "m4a"
    }
}

internal fun largeCover(url: String): String =
    url.replace(coverSizeSuffix, "=w1200-h1200-l90-rj")
