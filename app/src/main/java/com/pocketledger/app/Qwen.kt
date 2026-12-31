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

    fun startDownload(context: Context, url: String): Long {
        val target = file(context)
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle("Qwen model for Pocket Ledger")
            .setDescription("One-time download, about 1.6 GB")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(target))
        return dm.enqueue(req)
    }

    data class DownloadState(val running: Boolean, val done: Boolean, val failed: Boolean, val bytes: Long, val total: Long)

    fun downloadState(context: Context, id: Long): DownloadState? {
        if (id < 0) return null
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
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
        (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id)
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
