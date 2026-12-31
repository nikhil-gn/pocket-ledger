package com.pocketledger.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File

/** Where the Qwen model file lives, and how it gets there (download once, or import a file you copied over). */
object ModelStore {
    /**
     * Qwen2.5-1.5B-Instruct converted for MediaPipe / LiteRT (8-bit, 1,280-token context, about 1.6 GB).
     * Editable in Settings in case the file moves.
     */
    const val DEFAULT_URL =
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"

    private const val FILE_NAME = "qwen2.5-1.5b-instruct.task"

    fun file(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "models/$FILE_NAME")

    fun isReady(context: Context): Boolean = file(context).let { it.exists() && it.length() > 100_000_000L }

    /** Relative path inside the app's external files folder, where DownloadManager is allowed to write. */
    private const val SUBPATH = "models/$FILE_NAME"

    /**
     * Starts a system download (keeps going if the app is closed, shows progress in notifications).
     * Throws with a readable message if the phone's download service refuses it.
     */
    fun startDownload(context: Context, url: String): Long {
        val clean = url.trim()
        require(clean.startsWith("https://") || clean.startsWith("http://")) { "The download link must start with https://" }
        val target = file(context)
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: throw IllegalStateException("This phone's download service isn't available.")
        val req = DownloadManager.Request(Uri.parse(clean))
            .setTitle("Qwen model for Pocket Ledger")
            .setDescription("One-time download, about 1.6 GB")
            .setMimeType("application/octet-stream")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
        if (context.getExternalFilesDir(null) != null) {
            req.setDestinationInExternalFilesDir(context, null, SUBPATH)
        } else {
            req.setDestinationUri(Uri.fromFile(target))
        }
        return dm.enqueue(req)
    }

    /** Human-readable reason for a failed system download. */
    fun failureReason(context: Context, id: Long): String? {
        if (id < 0) return null
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return null
        return runCatching {
            dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
                if (!c.moveToFirst()) return null
                when (val r = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))) {
                    DownloadManager.ERROR_INSUFFICIENT_SPACE -> "There isn't enough free space; it needs about 1.7 GB."
                    DownloadManager.ERROR_DEVICE_NOT_FOUND -> "The phone's storage wasn't available."
                    DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "The link redirected too many times."
                    DownloadManager.ERROR_HTTP_DATA_ERROR, DownloadManager.ERROR_CANNOT_RESUME -> "The connection dropped. Try again on Wi-Fi."
                    in 400..599 -> "The server answered with error $r. The link may have moved."
                    else -> "Download error $r."
                }
            }
        }.getOrNull()
    }

    data class DownloadState(val running: Boolean, val done: Boolean, val failed: Boolean, val bytes: Long, val total: Long)

    fun downloadState(context: Context, id: Long): DownloadState? = runCatching { queryState(context, id) }.getOrNull()

    private fun queryState(context: Context, id: Long): DownloadState? {
        if (id < 0) return null
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return null
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) return null
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return DownloadState(
                running = status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED,
                done = status == DownloadManager.STATUS_SUCCESSFUL,
                failed = status == DownloadManager.STATUS_FAILED,
                bytes = bytes, total = total,
            )
        }
    }

    fun cancelDownload(context: Context, id: Long) {
        if (id < 0) return
        runCatching { (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id) }
    }

    /**
     * Fallback when the system download service refuses: downloads inside the app (the screen must stay open).
     * Resumes a partial file if one exists. Reports (bytes so far, total or -1).
     */
    fun downloadDirect(context: Context, url: String, onProgress: (Long, Long) -> Unit) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "$FILE_NAME.part")
        var link = url.trim()
        var conn: java.net.HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (java.net.URL(link).openConnection() as java.net.HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                if (part.exists() && part.length() > 0) setRequestProperty("Range", "bytes=${part.length()}-")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 8) {
                link = java.net.URL(java.net.URL(link), conn.getHeaderField("Location")).toString()
                conn.disconnect(); redirects++; continue
            }
            if (code !in 200..299) throw IllegalStateException("The server answered with error $code. The link may have moved.")
            break
        }
        val append = conn.responseCode == 206
        if (!append && part.exists()) part.delete()
        val already = if (append) part.length() else 0L
        val total = conn.contentLengthLong.let { if (it > 0) it + already else -1L }
        conn.inputStream.use { input ->
            java.io.FileOutputStream(part, append).use { out ->
                val buf = ByteArray(1 shl 16)
                var done = already
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done - lastReport > 4_000_000) { onProgress(done, total); lastReport = done }
                }
            }
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IllegalStateException("Couldn't save the model file.")
    }

    /** Copies a model file the user picked (for example one copied over USB) into app storage. */
    fun importFrom(context: Context, uri: Uri, onProgress: (Long) -> Unit) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "$FILE_NAME.part")
        context.contentResolver.openInputStream(uri)!!.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                    onProgress(total)
                }
            }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    fun delete(context: Context) {
        Qwen.close()
        file(context).delete()
    }
}

/**
 * Thin wrapper around MediaPipe's on-device LLM inference running Qwen.
 * One model instance, used from one background thread (the runtime isn't thread-safe).
 */
@OptIn(ExperimentalCoroutinesApi::class)
object Qwen {
    private val thread = Dispatchers.IO.limitedParallelism(1)
    private var engine: LlmInference? = null

    suspend fun generate(context: Context, prompt: String): String = withContext(thread) {
        val e = engine ?: load(context).also { engine = it }
        e.generateResponse(prompt)
    }

    private fun load(context: Context): LlmInference {
        val f = ModelStore.file(context)
        require(f.exists()) { "The Qwen model isn't downloaded yet." }
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(f.absolutePath)
            .setMaxTokens(1280)
            .build()
        return LlmInference.createFromOptions(context.applicationContext, options)
    }

    fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
