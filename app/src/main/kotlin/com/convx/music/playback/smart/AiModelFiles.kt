package com.convx.music.playback.smart

import android.content.Context
import android.util.Log
import com.convx.music.utils.YTPlayerUtils
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import okhttp3.Request

/**
 * Downloads optional ONNX models on first use instead of packaging them in every APK.
 * Files are pinned to an immutable source revision and verified against their Git blob SHA-1
 * before being made visible to ONNX Runtime. Interrupted downloads can resume safely.
 */
internal object AiModelFiles {
    private const val TAG = "KordAiModelFiles"
    private const val SOURCE_REVISION = "b6669cbdd81da9602c0cd4c66ecc08516888d233"
    private const val SOURCE_BASE =
        "https://raw.githubusercontent.com/Drako635/Convx/$SOURCE_REVISION/app/src/main/assets/"

    fun ensure(
        context: Context,
        name: String,
        expectedBytes: Long,
        expectedGitBlobSha: String,
    ): File {
        val directory = File(context.filesDir, "ai-models").apply { mkdirs() }
        val target = File(directory, name)
        if (isValid(target, expectedBytes, expectedGitBlobSha)) return target
        target.delete()

        // Reuse the previous in-app cache location when upgrading from an APK that bundled models.
        val legacy = File(context.filesDir, name)
        if (isValid(legacy, expectedBytes, expectedGitBlobSha) && legacy.renameTo(target)) return target
        legacy.delete()

        val part = File(directory, "$name.part")
        val existing = part.takeIf { it.exists() }?.length() ?: 0L
        val request = Request.Builder().url(SOURCE_BASE + name).apply {
            if (existing > 0L && existing < expectedBytes) header("Range", "bytes=$existing-")
        }.build()

        YTPlayerUtils.httpClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "Model download failed: HTTP ${response.code}" }
            val resumed = response.code == 206 && existing > 0L
            val offset = if (resumed) existing else 0L
            if (!resumed && part.exists()) part.delete()
            response.body.byteStream().use { input ->
                FileOutputStream(part, resumed).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var total = offset
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= expectedBytes) { "Model download exceeded expected size" }
                        output.write(buffer, 0, count)
                    }
                }
            }
        }

        check(isValid(part, expectedBytes, expectedGitBlobSha)) {
            "Downloaded model failed size or integrity verification"
        }
        check(part.renameTo(target)) { "Could not finalize downloaded model" }
        Log.i(TAG, "Installed $name (${target.length()} bytes)")
        return target
    }

    private fun isValid(file: File, expectedBytes: Long, expectedGitBlobSha: String): Boolean {
        if (!file.isFile || file.length() != expectedBytes) return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update("blob $expectedBytes\u0000".toByteArray(Charsets.UTF_8))
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) } == expectedGitBlobSha
        }.getOrDefault(false)
    }
}
