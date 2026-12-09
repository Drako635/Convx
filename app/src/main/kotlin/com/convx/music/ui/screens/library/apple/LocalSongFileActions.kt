/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
package com.convx.music.ui.screens.library.apple

import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.convx.music.LocalDatabase
import com.convx.music.db.entities.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.Environment
import android.app.RecoverableSecurityException

private sealed interface LocalSongFileOperation {
    val songs: List<Song>
    data class Rename(override val songs: List<Song>, val title: String) : LocalSongFileOperation
    data class Delete(override val songs: List<Song>) : LocalSongFileOperation
}

/**
 * Uses MediaStore's system confirmation UI on Android 11+, and the legacy write
 * permission / recoverable confirmation flow on older Android versions.
 */
@Composable
internal fun rememberLocalSongFileActions(): LocalSongFileActions {
    val context = LocalContext.current
    val database = LocalDatabase.current.get()
    var pending by remember { mutableStateOf<LocalSongFileOperation?>(null) }

    fun runApproved(operation: LocalSongFileOperation) {
        CoroutineScope(Dispatchers.IO).launch {
            val resolver = context.contentResolver
            operation.songs.forEach { song ->
                val uri = runCatching { Uri.parse(song.id) }.getOrNull() ?: return@forEach
                if (uri.scheme != "content" || !uri.authority.orEmpty().contains("media")) return@forEach
                when (operation) {
                    is LocalSongFileOperation.Delete -> {
                        val deleted = runCatching { resolver.delete(uri, null, null) }.getOrDefault(0)
                        if (deleted > 0) database.query { delete(song.song) }
                    }
                    is LocalSongFileOperation.Rename -> {
                        val newTitle = operation.title.trim()
                        if (newTitle.isBlank()) return@forEach
                        val oldName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                        val extension = oldName?.substringAfterLast('.', "").orEmpty()
                        val safeBase = newTitle
                            .replace(Regex("[\\\\/:*?\\"<>|Regex("""[\\/:*?"<>|]"""), "_")
                            .trim()
                            .trimEnd('.')
                        if (safeBase.isBlank()) return@forEach
                        val displayName = if (extension.isBlank()) safeBase else "$safeBase.$extension"
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                            put(MediaStore.Audio.Media.TITLE, safeBase)
                        }
                        val updated = runCatching { resolver.update(uri, values, null, null) }.getOrDefault(0)
                        if (updated > 0) database.query { update(song.song.copy(title = safeBase)) }
                    }
                }
            }
        }
    }

    fun runLegacy(operation: LocalSongFileOperation) {
        val resolver = context.contentResolver
        operation.songs.forEach { song ->
            val uri = Uri.parse(song.id)
            if (uri.scheme != "content" || !uri.authority.orEmpty().contains("media")) return@forEach
            when (operation) {
                is LocalSongFileOperation.Delete -> {
                    if (resolver.delete(uri, null, null) > 0) database.query { delete(song.song) }
                }
                is LocalSongFileOperation.Rename -> {
                    val title = operation.title.trim().replace(Regex("[\\\\/:*?\\"<>|Regex("""[\\/:*?"<>|]"""), "_").trim().trimEnd('.')
                    if (title.isBlank()) return@forEach
                    val oldName = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    val extension = oldName?.substringAfterLast('.', "").orEmpty()
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, if (extension.isBlank()) title else "$title.$extension")
                        put(MediaStore.Audio.Media.TITLE, title)
                    }
                    if (resolver.update(uri, values, null, null) > 0) {
                        database.query { update(song.song.copy(title = title)) }
                    }
                }
            }
        }
    }

    val intentSenderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val operation = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && operation != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && operation is LocalSongFileOperation.Delete) {
                CoroutineScope(Dispatchers.IO).launch {
                    operation.songs.forEach { song -> database.query { delete(song.song) } }
                }
            } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                try { runLegacy(operation) } catch (error: Exception) {
                    android.widget.Toast.makeText(context, error.localizedMessage ?: "No se pudo completar la operación", android.widget.Toast.LENGTH_LONG).show()
                }
            } else {
                runApproved(operation)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val operation = pending
        pending = null
        if (granted && operation != null) runApproved(operation)
    }

    fun launchSystemApproval(operation: LocalSongFileOperation) {
        pending = operation
        try {
            val uris = operation.songs.mapNotNull { runCatching { Uri.parse(it.id) }.getOrNull() }
                .filter { it.scheme == "content" && it.authority.orEmpty().contains("media") }
            if (uris.isEmpty()) { pending = null; return }
            val request = when (operation) {
                is LocalSongFileOperation.Delete -> MediaStore.createDeleteRequest(context.contentResolver, uris)
                is LocalSongFileOperation.Rename -> MediaStore.createWriteRequest(context.contentResolver, uris)
            }
            intentSenderLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } catch (error: Exception) {
            pending = null
            android.widget.Toast.makeText(context, error.localizedMessage ?: "No se pudo solicitar autorización", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun execute(operation: LocalSongFileOperation) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            launchSystemApproval(operation)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            pending = operation
            permissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            // Android 10 can require a one-time, per-file system confirmation.
            pending = operation
            try {
                runLegacy(operation)
                pending = null
            } catch (error: RecoverableSecurityException) {
                intentSenderLauncher.launch(
                    IntentSenderRequest.Builder(error.userAction.actionIntent.intentSender).build(),
                )
            } catch (error: Exception) {
                pending = null
                android.widget.Toast.makeText(context, error.localizedMessage ?: "No se pudo modificar el archivo", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    return remember(context, database) {
        LocalSongFileActions(
            rename = { song, title -> execute(LocalSongFileOperation.Rename(listOf(song), title)) },
            delete = { song -> execute(LocalSongFileOperation.Delete(listOf(song))) },
            deleteMany = { songs -> if (songs.isNotEmpty()) execute(LocalSongFileOperation.Delete(songs)) },
        )
    }
}

internal class LocalSongFileActions(
    val rename: (Song, String) -> Unit,
    val delete: (Song) -> Unit,
    val deleteMany: (List<Song>) -> Unit,
)
