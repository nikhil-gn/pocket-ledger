package com.pocketledger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.pocketledger.core.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Model download/import, AI switches, learned rules, imported statements, and data reset. */
class SettingsActivity : Activity() {

    private val scope = MainScope()
    private lateinit var content: LinearLayout
    private lateinit var modelStatus: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val poll = object : Runnable {
        override fun run() { updateModelStatus(); handler.postDelayed(this, 1500) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = vbox(12)
        setContentView(ScrollView(this).apply { setBackgroundColor(Palette.bg); addView(content) })
        render()
    }

    override fun onResume() { super.onResume(); handler.post(poll) }
    override fun onPause() { handler.removeCallbacks(poll); super.onPause() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun render() {
        content.removeAllViews()
        val prefs = app.prefs

        // ---- Model
        modelStatus = label("", 14f, Palette.muted)
        val urlField = EditText(this).apply { setText(prefs.modelUrl); textSize = 12f; setSingleLine() }
        content.addView(card().apply {
            addView(label("On-device AI (Qwen2.5 1.5B)", 16f, bold = true))
            addView(label("Optional. Qwen runs fully on this phone and helps with merchants the rules don't know and with unusual statement layouts. It needs a one-time download of about 1.6 GB, and a phone with 6 GB of RAM or more.", 13f, Palette.muted), lp().apply { topMargin = dp(4) })
            addView(modelStatus, lp().apply { topMargin = dp(8) })
            addView(hbox().apply {
                addView(button("Download") {
                    prefs.modelUrl = urlField.text.toString().trim()
                    try {
                        prefs.downloadId = ModelStore.startDownload(this@SettingsActivity, prefs.modelUrl)
                        toast("Download started. You'll see its progress here and in your notifications.")
                    } catch (e: Exception) {
                        showError("The phone's download service refused", e, offerDirect = true)
                    }
                    updateModelStatus()
                }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(button("Import file") { pickModel() }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(button("Delete") {
                    ModelStore.cancelDownload(this@SettingsActivity, prefs.downloadId)
                    prefs.downloadId = -1
                    ModelStore.delete(this@SettingsActivity)
                    updateModelStatus()
                }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            addView(label("Download link (change only if the file has moved)", 12f, Palette.muted), lp().apply { topMargin = dp(8) })
            addView(urlField)
            addView(switch("Use Qwen for categories rules don't cover", prefs.aiCategories) { prefs.aiCategories = it })
            addView(switch("Use Qwen when a statement layout isn't recognised", prefs.aiParsing) { prefs.aiParsing = it })
            addView(button("Label uncategorised transactions with Qwen now") { relabel() })
        })

        // ---- Learned rules
        val rules = app.db.rules()
        content.addView(card().apply {
            addView(label("Your category rules", 16f, bold = true))
            addView(label(if (rules.isEmpty()) "None yet. When you change a transaction's category and choose Remember, it shows up here." else "${rules.size} rules. Tap one to delete it.", 13f, Palette.muted))
            rules.entries.take(200).forEach { (merchant, cat) ->
                addView(label("$merchant → ${cat.label}", 14f).apply {
                    setPadding(0, dp(8), 0, dp(8))
                    setOnClickListener { confirm("Delete the rule for \"$merchant\"?") { app.db.deleteRule(merchant); render() } }
                })
            }
        }, lp().apply { topMargin = dp(12) })

        // ---- Statements
        val statements = app.db.statements()
        val fmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        content.addView(card().apply {
            addView(label("Imported statements", 16f, bold = true))
            if (statements.isEmpty()) addView(label("None yet.", 13f, Palette.muted))
            statements.forEach { s ->
                val range = if (s.from != null && s.to != null) "${s.from.format(fmt)} – ${s.to.format(fmt)}" else ""
                addView(label("${s.name}\n$range · ${s.count} new transactions", 14f).apply {
                    setPadding(0, dp(8), 0, dp(8))
                    setOnClickListener { confirm("Delete ${s.name} and its ${s.count} transactions?") { app.db.deleteStatement(s.id); render() } }
                })
            }
        }, lp().apply { topMargin = dp(12) })

        // ---- Data
        content.addView(card().apply {
            addView(label("Privacy", 16f, bold = true))
            addView(label("Statements, transactions and rules are stored only in this app's private storage. Nothing is uploaded; the internet is used only to download the model.", 13f, Palette.muted))
            addView(button("Delete all data") { confirm("Delete all statements, transactions and rules? This can't be undone.") { app.db.deleteAll(); render() } })
        }, lp().apply { topMargin = dp(12); bottomMargin = dp(24) })

        updateModelStatus()
    }

    private fun switch(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        this.text = text
        isChecked = checked
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    private fun confirm(message: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("Delete") { _, _ -> action() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun updateModelStatus() = runCatching { updateModelStatusInner() }

    private fun updateModelStatusInner() {
        if (!::modelStatus.isInitialized) return
        val prefs = app.prefs
        val state = ModelStore.downloadState(this, prefs.downloadId)
        modelStatus.text = when {
            state != null && state.running -> {
                val pct = if (state.total > 0) " ${state.bytes * 100 / state.total}%" else ""
                "Downloading…$pct (${state.bytes / 1_000_000} MB). You can leave this screen."
            }
            state != null && state.failed -> "The download failed. " + (ModelStore.failureReason(this, prefs.downloadId) ?: "Check the connection or the link, then try again.")
            ModelStore.isReady(this) -> "Ready: ${ModelStore.file(this).length() / 1_000_000} MB on this phone."
            else -> "Not downloaded."
        }
    }

    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()

    private fun showError(title: String, e: Throwable, offerDirect: Boolean = false) {
        val details = CrashLog.describe(e)
        val b = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage((e.message ?: e.javaClass.simpleName) +
                (if (offerDirect) "\n\nI can download it inside the app instead; keep this screen open until it finishes." else "") +
                "\n\nYou can also copy the model file to the phone yourself and use Import file.")
            .setNeutralButton("Copy details") { _, _ -> copy(details) }
        if (offerDirect) b.setPositiveButton("Download in app") { _, _ -> downloadInApp() }.setNegativeButton("Cancel", null)
        else b.setPositiveButton("OK", null)
        b.show()
    }

    private fun downloadInApp() {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scope.launch {
            val busy = BusyDialog(this@SettingsActivity, "Downloading Qwen")
            busy.show()
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    ModelStore.downloadDirect(this@SettingsActivity, app.prefs.modelUrl) { done, total ->
                        val pct = if (total > 0) " (${done * 100 / total}%)" else ""
                        busy.update("${done / 1_000_000} MB$pct. Keep this screen open.")
                    }
                }.exceptionOrNull()
            }
            busy.dismiss()
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            updateModelStatus()
            if (err != null) showError("The download stopped", err)
            else toast("Qwen is ready.")
        }
    }

    private fun copy(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Pocket Ledger error", text))
        toast("Copied")
    }

    private fun pickModel() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
        }, REQ_MODEL)
    }

    @Deprecated("Platform API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQ_MODEL || resultCode != RESULT_OK || uri == null) return
        scope.launch {
            val busy = BusyDialog(this@SettingsActivity, "Copying model")
            busy.show()
            val err = withContext(Dispatchers.IO) {
                runCatching { ModelStore.importFrom(this@SettingsActivity, uri) { busy.update("${it / 1_000_000} MB copied") } }.exceptionOrNull()
            }
            busy.dismiss()
            updateModelStatus()
            if (err != null) AlertDialog.Builder(this@SettingsActivity).setMessage("Couldn't copy the file: ${err.message}").setPositiveButton("OK", null).show()
        }
    }

    private fun relabel() {
        if (!ModelStore.isReady(this)) {
            AlertDialog.Builder(this).setMessage("Download or import the Qwen model first.").setPositiveButton("OK", null).show()
            return
        }
        scope.launch {
            val busy = BusyDialog(this@SettingsActivity, "Labelling with Qwen")
            busy.show()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rows = app.db.needingAi().filter { it.category == Category.OTHER || it.category == Category.INCOME || it.category == Category.TRANSFERS }
                    StatementImporter(this@SettingsActivity).labelWithQwen(rows) { busy.update(it) } to rows.size
                }
            }
            busy.dismiss()
            val msg = result.fold({ (n, total) -> "Qwen labelled $n of $total transactions." }, { "Qwen couldn't run: ${it.message}" })
            AlertDialog.Builder(this@SettingsActivity).setMessage(msg).setPositiveButton("OK", null).show()
        }
    }

    companion object { private const val REQ_MODEL = 42 }
}
