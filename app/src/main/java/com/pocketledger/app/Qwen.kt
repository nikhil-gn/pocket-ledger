package com.pocketledger.app

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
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

    /** Thrown when the person stops the download; the partial file is kept so it can resume. */
    class Stopped : Exception("Stopped")

    /** The server refused the link: retrying won't help. */
    class HttpError(message: String) : Exception(message)

    /** Removes a download left in Android's download service by version 0.2.0 or earlier. */
    fun cancelLegacyDownload(context: Context, id: Long) {
        if (id < 0) return
        runCatching { (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id) }
    }

    /** Bytes of a partial download already on the phone (it resumes from here). */
    fun partialBytes(context: Context): Long = File(file(context).parentFile, "$FILE_NAME.part").let { if (it.exists()) it.length() else 0L }

    /**
     * Downloads inside the app (run it from [SmartSortingService] so it keeps going in the background).
     * Resumes a partial file if one exists. Reports (bytes so far, total or -1).
     */
    fun downloadDirect(context: Context, url: String, isStopped: () -> Boolean, onProgress: (Long, Long) -> Unit) {
        val clean = url.trim()
        if (!clean.startsWith("https://") && !clean.startsWith("http://")) throw HttpError("The download link must start with https://")
        val target = file(context)
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "$FILE_NAME.part")
        var link = clean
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
            if (code == 416 && part.exists() && part.length() > 100_000_000L) {
                // The partial file is already complete.
                conn.disconnect()
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) throw IllegalStateException("Couldn't save the model file.")
                return
            }
            if (code in 300..399 && redirects < 8) {
                link = java.net.URL(java.net.URL(link), conn.getHeaderField("Location")).toString()
                conn.disconnect(); redirects++; continue
            }
            if (code !in 200..299) throw HttpError("The server answered with error $code. The link may have moved.")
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
                    if (isStopped()) { out.flush(); conn.disconnect(); throw Stopped() }
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (done - lastReport > 1_000_000) { onProgress(done, total); lastReport = done }
                }
            }
        }
        if (total > 0 && part.length() < total) throw java.io.IOException("The connection closed early.")
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IllegalStateException("Couldn't save the model file.")
        onProgress(target.length(), target.length())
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
        File(file(context).parentFile, "$FILE_NAME.part").delete()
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

    /**
     * One answer, with sampling turned down (temperature 0, top-1) so the model answers the same way every time.
     * Falls back to the engine's default call if a session can't be made on this phone.
     */
    suspend fun generate(context: Context, prompt: String): String = withContext(thread) {
        val e = engine ?: load(context).also { engine = it }
        val viaSession = runCatching {
            val opts = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTopK(1).setTopP(1f).setTemperature(0f).setRandomSeed(7).build()
            LlmInferenceSession.createFromOptions(e, opts).use { s -> s.addQueryChunk(prompt); s.generateResponse() }
        }
        viaSession.getOrElse { e.generateResponse(prompt) }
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

/** The last smart sorting run's questions and answers, kept on the phone so a wrong result can be checked. */
object SmartSortLog {
    private const val MAX = 60_000
    private val buf = StringBuilder()

    @Synchronized fun start() { buf.setLength(0) }

    @Synchronized fun add(title: String, prompt: String, answer: String, ms: Long) {
        if (buf.length > MAX) return
        buf.append("=== ").append(title).append(" · ").append(ms / 1000.0).append(" s\n")
        buf.append("--- asked\n").append(prompt.substringAfter("Payments:\n").take(2000)).append("\n")
        buf.append("--- answered\n").append(answer.take(2000)).append("\n\n")
    }

    @Synchronized fun save(context: Context) = runCatching { File(context.filesDir, "smart-sort-log.txt").writeText(buf.toString()) }

    fun read(context: Context): String = runCatching { File(context.filesDir, "smart-sort-log.txt").readText() }.getOrDefault("")
}
