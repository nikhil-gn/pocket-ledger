package com.pocketledger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import com.pocketledger.core.Money
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shared by Home and Activity: adding statements (picker, shared files, the sample) and the result screen. */
abstract class BaseActivity : Activity() {

    protected val scope = MainScope()

    /** Called after statements are added or data changes. */
    abstract fun reload()

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    // Redraw when smart sorting finishes in the background while this screen is open.
    private val watcher = android.os.Handler(android.os.Looper.getMainLooper())
    private var seenVersion = -1
    private val watch = object : Runnable {
        override fun run() {
            val v = SmartSorting.version
            if (seenVersion != -1 && v != seenVersion) reload()
            seenVersion = v
            watcher.postDelayed(this, 2000)
        }
    }
    override fun onResume() { super.onResume(); seenVersion = SmartSorting.version; watcher.postDelayed(watch, 2000) }
    override fun onPause() { watcher.removeCallbacks(watch); super.onPause() }

    fun pickPdf() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_PDF)
    }

    @Deprecated("Platform API; fine for this flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PDF || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) else data.data?.let { uris.add(it) }
        importAll(uris.map { it to null })
    }

    /** Copies the bundled made-up statement out of the app and adds it, labelled as a sample. */
    fun importSample() {
        val f = File(cacheDir, "sample-statement.pdf")
        assets.open("sample-statement.pdf").use { input -> f.outputStream().use { input.copyTo(it) } }
        importAll(listOf(Uri.fromFile(f) to SAMPLE_NAME))
    }

    fun importAll(items: List<Pair<Uri, String?>>) {
        if (items.isEmpty()) return
        scope.launch {
            val busy = BusyDialog(this@BaseActivity, "Reading your statement")
            busy.show()
            val results = ArrayList<StatementImporter.Outcome>()
            val problems = ArrayList<String>()
            for ((uri, name) in items) {
                var password: String? = null
                var wrong = false
                while (true) {
                    try {
                        val importer = StatementImporter(this@BaseActivity)
                        val parsed = withContext(Dispatchers.IO) { importer.read(uri, password, name) { busy.update(it) } }
                        if (parsed.result.transactions.isEmpty()) {
                            results += withContext(Dispatchers.IO) { importer.save(parsed, -1) { busy.update(it) } }
                            break
                        }
                        val accountId: Long? = if (name == SAMPLE_NAME) withContext(Dispatchers.IO) {
                            app.db.accounts().firstOrNull { it.name == SAMPLE_ACCOUNT }?.id ?: app.db.addAccount(SAMPLE_ACCOUNT, null, null)
                        } else {
                            busy.dismiss()
                            chooseAccount(parsed).also { busy.show() }
                        }
                        if (accountId == null) { problems += "${parsed.fileName} wasn't saved."; break }
                        results += withContext(Dispatchers.IO) { importer.save(parsed, accountId) { busy.update(it) } }
                        break
                    } catch (e: PasswordNeededException) {
                        busy.dismiss()
                        password = askPassword("This statement", wrong)
                        if (password == null) { problems += "A password-protected statement was skipped."; break }
                        wrong = true
                        busy.show()
                    } catch (e: Exception) {
                        problems += "One file couldn't be read: ${e.message ?: e.javaClass.simpleName}"
                        break
                    }
                }
            }
            busy.dismiss()
            // Show everything again, so the statement just added is in view.
            if (results.any { it.added > 0 } && !app.viewScope.isAll) { app.viewScope = ViewScope(); app.period = null }
            reload()
            showResult(results, problems)
        }
    }

    private fun showResult(results: List<StatementImporter.Outcome>, problems: List<String>) {
        val fmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        val lines = ArrayList<String>()
        var unsorted = 0
        for (o in results) {
            if (o.found == 0) {
                lines += "I couldn't find any transactions in ${o.fileName}." +
                    (if (!ModelStore.isReady(this)) " Smart sorting (in You) can try unusual layouts." else "")
                continue
            }
            val range = if (o.result.fromDate != null && o.result.toDate != null) " from ${o.result.fromDate!!.format(fmt)} to ${o.result.toDate!!.format(fmt)}" else ""
            lines += "Found ${o.found} transactions$range."
            val cmp = o.result.balanceComparable
            if (cmp > 0) lines += if (o.result.balanceMatched == cmp) "✓ Every balance matches your bank's." else "${cmp - o.result.balanceMatched} balances didn't match your bank's. Worth a quick look."
            if (o.duplicates > 0) lines += "${o.duplicates} were already saved from an earlier statement, so they weren't added twice."
            if (o.usedOcr) lines += "It looked like a scanned copy, so I read it with on-device text recognition."
            unsorted += o.unsorted
        }
        lines += problems
        val b = AlertDialog.Builder(this).setTitle(if (results.any { it.found > 0 }) "Your statement is in" else "Nothing added")
            .setMessage(lines.joinToString("\n\n"))
        val busyNow = SmartSorting.busy
        if (unsorted > 0 && ModelStore.isReady(this) && app.prefs.aiCategories) {
            // Saved already; sort in the background so nobody waits on the model.
            if (!busyNow) startSmartSorting(this, SmartSortingService.ACTION_SORT)
            b.setMessage(lines.joinToString("\n\n") + "\n\n$unsorted payments need a category. Smart sorting is working on them in the background, one question per payee. You can keep using the app.")
            b.setPositiveButton("See my money", null)
        } else if (unsorted > 0 && !ModelStore.isReady(this) && !busyNow) {
            b.setMessage(lines.joinToString("\n\n") + "\n\n$unsorted payments in this statement need a category. Smart sorting can sort most of them on this phone. It's a one-time 1.6 GB download that runs in the background; Wi-Fi is best.")
            b.setPositiveButton("Download smart sorting") { _, _ -> startModelDownload() }
            b.setNegativeButton("Not now", null)
        } else {
            if (unsorted > 0) b.setMessage(lines.joinToString("\n\n") + "\n\n$unsorted payments in this statement need a category. You can sort them from Home.")
            b.setPositiveButton("See my money", null)
        }
        b.show()
    }

    private fun startModelDownload() {
        val err = startSmartSorting(this, SmartSortingService.ACTION_DOWNLOAD)
        if (err != null) AlertDialog.Builder(this).setMessage("The download couldn't start: $err. You can try again from You.")
            .setPositiveButton("OK", null).show()
        else android.widget.Toast.makeText(this, "Downloading smart sorting in the background. You can keep using the app, or close it.", android.widget.Toast.LENGTH_LONG).show()
    }

    protected fun fmtMoney(minor: Long) = Money.format(minor, decimals = false)

    companion object {
        const val REQ_PDF = 41
        const val SAMPLE_NAME = "Sample statement (made-up)"
        const val SAMPLE_ACCOUNT = "Sample account"
    }
}

/** Asks once for permission to show the progress notification (Android 13+), then starts the background work. Returns an error, or null. */
fun startSmartSorting(activity: Activity, action: String): String? {
    if (android.os.Build.VERSION.SDK_INT >= 33 &&
        activity.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) runCatching { activity.requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 51) }
    return runCatching { SmartSortingService.start(activity, action) }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
}
