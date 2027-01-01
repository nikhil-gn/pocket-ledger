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
                        results += withContext(Dispatchers.IO) { StatementImporter(this@BaseActivity).import(uri, password, name) { busy.update(it) } }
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
        if (unsorted > 0 && !ModelStore.isReady(this)) {
            b.setMessage(lines.joinToString("\n\n") + "\n\n$unsorted payments didn't match a known shop. Smart sorting can sort most of them on this phone. It's a one-time 1.6 GB download; Wi-Fi is best.")
            b.setPositiveButton("Download smart sorting") { _, _ -> startModelDownload() }
            b.setNegativeButton("Not now", null)
        } else b.setPositiveButton("See my money", null)
        b.show()
    }

    private fun startModelDownload() {
        try {
            app.prefs.downloadId = ModelStore.startDownload(this, app.prefs.modelUrl)
            android.widget.Toast.makeText(this, "Downloading smart sorting. You can keep using the app.", android.widget.Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            AlertDialog.Builder(this).setMessage("The download couldn't start: ${e.message}. You can try again from You → Smart sorting.")
                .setPositiveButton("OK", null).show()
        }
    }

    protected fun fmtMoney(minor: Long) = Money.format(minor, decimals = false)

    companion object {
        const val REQ_PDF = 41
        const val SAMPLE_NAME = "Sample statement (made-up)"
    }
}
