package com.pocketledger.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.needsCategory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Downloads the Qwen model inside the app, in the background, with a progress notification, and resumes if
 * the connection drops. When the file is in, it sorts the payments that still need a category.
 * Also runs "Sort N payments now" from You, so sorting never blocks the screen.
 *
 * Android's own download service is not used: on some phones it refuses the app's folder ("Unsupported path").
 */
class SmartSortingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { SmartSorting.stopRequested = true; return START_NOT_STICKY }
            ACTION_DOWNLOAD, ACTION_SORT -> Unit
            else -> { stopSelf(startId); return START_NOT_STICKY }
        }
        if (SmartSorting.busy) return START_NOT_STICKY
        SmartSorting.busy = true
        SmartSorting.stopRequested = false
        val download = intent.action == ACTION_DOWNLOAD
        goForeground(if (download) "Downloading smart sorting" else "Sorting payments", "Starting…", 0, 0)
        Thread({ work(download) }, "smart-sorting").start()
        return START_NOT_STICKY
    }

    private fun work(download: Boolean) {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketLedger:smart-sorting").apply { setReferenceCounted(false); acquire(3 * 60 * 60 * 1000L) }
        @Suppress("DEPRECATION")
        val wifi = runCatching {
            (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PocketLedger:download").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        try {
            if (download && !ModelStore.isReady(this)) downloadWithRetries()
            if (SmartSorting.stopRequested) { finish(SmartSorting.Phase.IDLE, null); return }
            if (!ModelStore.isReady(this)) throw IllegalStateException("The model file isn't complete. Try the download again.")
            if (app.prefs.aiCategories || !download) sortNow() else finish(SmartSorting.Phase.READY, null)
        } catch (e: Throwable) {
            finish(SmartSorting.Phase.FAILED, e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { wake.release() }
            runCatching { wifi?.release() }
        }
    }

    private fun downloadWithRetries() {
        SmartSorting.set(SmartSorting.Phase.DOWNLOADING)
        val waits = longArrayOf(3, 8, 15, 30, 60, 90)
        var attempt = 0
        while (true) {
            try {
                var lastPct = -1
                ModelStore.downloadDirect(this, app.prefs.modelUrl, { SmartSorting.stopRequested }) { done, total ->
                    SmartSorting.bytes = done; SmartSorting.total = total
                    val pct = if (total > 0) (done * 100 / total).toInt() else -1
                    if (pct != lastPct) {
                        lastPct = pct
                        val text = if (total > 0) "${done / 1_000_000} of ${total / 1_000_000} MB" else "${done / 1_000_000} MB"
                        goForeground("Downloading smart sorting", text, if (total > 0) 100 else 0, pct.coerceAtLeast(0))
                    }
                }
                return
            } catch (e: ModelStore.Stopped) {
                return
            } catch (e: ModelStore.HttpError) {
                throw e
            } catch (e: Exception) {
                // Dropped connection: wait a little and pick up where the partial file ends.
                if (attempt >= waits.size) throw IllegalStateException("The connection kept dropping. The download will continue from ${SmartSorting.bytes / 1_000_000} MB when you try again.")
                val wait = waits[attempt++]
                goForeground("Downloading smart sorting", "Connection dropped. Trying again in $wait s", 0, 0)
                for (i in 0 until wait * 10) { if (SmartSorting.stopRequested) return; Thread.sleep(100) }
            }
        }
    }

    private fun sortNow() {
        val db = app.db
        val seen = HashSet<Long>()
        val changes = ArrayList<StatementImporter.Change>()
        SmartSortLog.start()
        SmartSorting.sortDone = 0
        SmartSorting.sortTotal = 0
        // A statement added while sorting runs gets picked up in the next round.
        for (round in 0 until 3) {
            val rows = db.needingAi().filter { needsCategory(it.category, it.source) && it.id !in seen }
            if (rows.isEmpty() || SmartSorting.stopRequested) break
            seen += rows.map { it.id }
            val base = SmartSorting.sortDone
            SmartSorting.sortTotal += rows.size
            SmartSorting.set(SmartSorting.Phase.SORTING)
            try {
                runBlocking {
                    StatementImporter(this@SmartSortingService).labelWithQwen(rows, { text ->
                        goForeground("Sorting payments", text, SmartSorting.sortTotal, SmartSorting.sortDone)
                    }, changes) { done ->
                        SmartSorting.sortDone = base + done
                        SmartSorting.bump()
                        if (SmartSorting.stopRequested) throw ModelStore.Stopped()
                    }
                }
            } catch (e: ModelStore.Stopped) {
                break
            }
        }
        // Keep what was sorted so far; it can still be undone.
        SmartSorting.saveUndo(this, changes)
        SmartSortLog.save(this)
        finish(SmartSorting.Phase.READY, null, sorted = if (seen.isEmpty()) 0 else changes.size, considered = seen.size)
    }

    private fun finish(phase: SmartSorting.Phase, error: String?, sorted: Int = -1, considered: Int = 0) {
        SmartSorting.error = error
        if (sorted >= 0) { SmartSorting.lastSorted = sorted; SmartSorting.lastConsidered = considered }
        SmartSorting.set(phase)
        SmartSorting.busy = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        val (title, text) = when {
            phase == SmartSorting.Phase.FAILED -> "Smart sorting stopped" to (error ?: "Something went wrong.")
            phase == SmartSorting.Phase.IDLE -> null to null
            sorted > 0 -> "Smart sorting is ready" to "Sorted $sorted of $considered payments. Open Pocket Ledger to check them."
            sorted == 0 && considered > 0 -> "Smart sorting is ready" to "It couldn't place the $considered payments that need a category. You can sort them by hand."
            else -> "Smart sorting is ready" to "New statements will be sorted as you add them."
        }
        if (title != null) notifier().notify(NOTIF_DONE, builder().setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).build())
        stopSelf()
    }

    // ------------------------------------------------------------ notifications

    private fun notifier() = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

    private fun builder(): Notification.Builder {
        val nm = notifier()
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Smart sorting", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of the one-time model download and of sorting payments"
            })
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setContentIntent(open)
    }

    private fun goForeground(title: String, text: String, max: Int, progress: Int) {
        val stop = PendingIntent.getService(this, 1, Intent(this, SmartSortingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = builder().setContentTitle(title).setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(max, progress, max == 0)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_PROGRESS, n)
    }

    companion object {
        const val ACTION_DOWNLOAD = "com.pocketledger.app.DOWNLOAD_MODEL"
        const val ACTION_SORT = "com.pocketledger.app.SORT_PAYMENTS"
        const val ACTION_STOP = "com.pocketledger.app.STOP_SMART_SORTING"
        private const val CHANNEL = "smart_sorting"
        private const val NOTIF_PROGRESS = 7
        private const val NOTIF_DONE = 8

        fun start(context: Context, action: String) {
            if (SmartSorting.busy) return
            context.startForegroundService(Intent(context, SmartSortingService::class.java).setAction(action))
        }

        fun stop(context: Context) {
            SmartSorting.stopRequested = true
        }
    }
}

/** What the background work is doing, for the screens to show. Lives as long as the app's process. */
object SmartSorting {
    enum class Phase { IDLE, DOWNLOADING, SORTING, READY, FAILED }

    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var busy = false
    @Volatile var stopRequested = false
    @Volatile var bytes = 0L
    @Volatile var total = -1L
    @Volatile var sortDone = 0
    @Volatile var sortTotal = 0
    @Volatile var error: String? = null
    @Volatile var lastSorted = -1
    @Volatile var lastConsidered = 0
    /** Bumped on every change so screens can tell when to redraw. */
    @Volatile var version = 0
        private set

    fun set(p: Phase) { phase = p; version++ }
    fun bump() { version++ }

    private fun undoFile(c: Context) = File(c.filesDir, "last-smart-sort.json")

    fun saveUndo(c: Context, changes: List<StatementImporter.Change>) {
        val arr = JSONArray()
        changes.forEach { arr.put(JSONObject().put("id", it.id).put("category", it.before.name).put("source", it.beforeSource.name).put("after", it.after.name)) }
        runCatching { undoFile(c).writeText(JSONObject().put("at", System.currentTimeMillis()).put("rows", arr).toString()) }
    }

    /** How many rows the last sort changed that can still be undone, or 0. */
    fun undoCount(c: Context): Int = runCatching { JSONObject(undoFile(c).readText()).getJSONArray("rows").length() }.getOrDefault(0)

    /** Puts back the categories from before the last sort, except rows the person has changed since. Returns how many. */
    fun undo(c: Context): Int {
        val f = undoFile(c)
        val rows = runCatching { JSONObject(f.readText()).getJSONArray("rows") }.getOrNull() ?: return 0
        val db = c.app.db
        val current = db.byIds((0 until rows.length()).map { rows.getJSONObject(it).getLong("id") }).associateBy { it.id }
        var n = 0
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            val now = current[o.getLong("id")] ?: continue
            if (now.source != CategorySource.AI || now.category.name != o.getString("after")) continue
            db.setCategory(now.id, Category.valueOf(o.getString("category")), CategorySource.valueOf(o.getString("source")))
            n++
        }
        f.delete()
        lastSorted = -1
        version++
        return n
    }

    fun clearUndo(c: Context) { undoFile(c).delete(); lastSorted = -1; version++ }
}
