package com.example.jarvisassistant

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ModelManager {
    const val MODEL_FILENAME = "gemma-model.litertlm"
    private const val MIN_VALID_BYTES = 100_000_000L // sanity guard against empty/HTML error pages

    fun interface ProgressCallback {
        fun onProgress(bytesDone: Long, totalBytes: Long)
    }

    fun getModelFile(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, MODEL_FILENAME)
    }

    fun isModelReady(context: Context): Boolean {
        val file = getModelFile(context)
        return file.exists() && file.length() >= MIN_VALID_BYTES
    }

    fun downloadModel(context: Context, urlStr: String, cb: ProgressCallback?) {
        val target = getModelFile(context)
        val temp = File(target.parentFile, "$MODEL_FILENAME.part")
        if (temp.exists()) temp.delete()

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
        }

        try {
            conn.connect()
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Download failed: HTTP ${conn.responseCode}")
            }

            val total = conn.contentLengthLong
            var done = 0L
            val buffer = ByteArray(64 * 1024)

            conn.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        done += read
                        cb?.onProgress(done, total)
                    }
                    output.flush()
                }
            }

            if (temp.length() < MIN_VALID_BYTES) {
                temp.delete()
                throw IllegalStateException("Downloaded file is too small to be a valid model.")
            }

            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                throw IllegalStateException("Failed to finalize model file.")
            }
        } catch (e: Exception) {
            if (temp.exists()) temp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    fun importFromUri(context: Context, sourceUri: Uri, cb: ProgressCallback?) {
        val target = getModelFile(context)
        val temp = File(target.parentFile, "$MODEL_FILENAME.part")
        if (temp.exists()) temp.delete()

        try {
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: throw IllegalStateException("Unable to open selected backup file.")

            var done = 0L
            val buffer = ByteArray(64 * 1024)

            input.use { src ->
                FileOutputStream(temp).use { dst ->
                    while (true) {
                        val read = src.read(buffer)
                        if (read == -1) break
                        dst.write(buffer, 0, read)
                        done += read
                        cb?.onProgress(done, -1L)
                    }
                    dst.flush()
                }
            }

            if (temp.length() < MIN_VALID_BYTES) {
                temp.delete()
                throw IllegalStateException("Selected file is too small to be a valid model.")
            }

            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                throw IllegalStateException("Failed to finalize imported model.")
            }
        } catch (e: Exception) {
            if (temp.exists()) temp.delete()
            throw e
        }
    }

    fun exportToUri(context: Context, destUri: Uri, cb: ProgressCallback?) {
        val source = getModelFile(context)
        if (!source.exists()) {
            throw IllegalStateException("No local model found to back up.")
        }

        val output = context.contentResolver.openOutputStream(destUri)
            ?: throw IllegalStateException("Unable to open backup destination.")

        val total = source.length()
        var done = 0L
        val buffer = ByteArray(64 * 1024)

        FileInputStream(source).use { src ->
            output.use { dst ->
                while (true) {
                    val read = src.read(buffer)
                    if (read == -1) break
                    dst.write(buffer, 0, read)
                    done += read
                    cb?.onProgress(done, total)
                }
                dst.flush()
            }
        }
    }
}
