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
import com.pocketledger.core.needsCategory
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
    private lateinit var modelCard: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var shownKey = ""
    private val poll = object : Runnable {
        override fun run() { refreshModelCard(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.bg
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        content = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        val root = vbox().apply { setBackgroundColor(Palette.bg) }
        root.addView(topBar("You"))
        root.addView(ScrollView(this).apply { addView(content) }, lp(h = 0, weight = 1f))
        root.addView(bottomNav(Tab.YOU))
        setContentView(root)
    }

    // Rebuilt every time: this screen is brought back (not recreated) after statements are added elsewhere.
    override fun onResume() { super.onResume(); render(); handler.post(poll) }
    override fun onPause() { handler.removeCallbacks(poll); super.onPause() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun render() {
        content.removeAllViews()
        val prefs = app.prefs

        // ---- Model
        modelCard = card()
        content.addView(modelCard)
        shownKey = ""
        refreshModelCard()

        // ---- Learned rules
        val rules = app.db.rules()
        content.addView(card().apply {
            addView(label("Categories you taught", 17f, bold = true))
            addView(label(if (rules.isEmpty()) "None yet. When you change a payment's category and choose Always, it shows up here." else "${rules.size} rules. Tap one to delete it.", 13f, Palette.muted))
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
            addView(label("Statements", 17f, bold = true))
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
            addView(label("Privacy & data", 17f, bold = true))
            addView(label("Statements, transactions and rules are stored only in this app's private storage. Nothing is uploaded; the internet is used only to download the model.", 13f, Palette.muted))
            addView(button("Delete all data") { confirm("Delete all statements, transactions and rules? This can't be undone.") { app.db.deleteAll(); app.period = null; render() } }.apply { setTextColor(Palette.inkRed) }, lp().apply { topMargin = dp(8) })
        }, lp().apply { topMargin = dp(12); bottomMargin = dp(24) })
    }

    /** Redraws the smart sorting card when its state changes; otherwise only updates the progress line. */
    private fun refreshModelCard() {
        if (!::modelCard.isInitialized) return
        val ready = ModelStore.isReady(this)
        val unsorted = if (SmartSorting.busy) 0 else app.db.needingAi().count { needsCategory(it.category, it.source) }
        val key = "${SmartSorting.phase}|${SmartSorting.busy}|$ready|$unsorted|${SmartSorting.undoCount(this)}|${SmartSorting.version}"
        if (key != shownKey) { shownKey = key; buildModelCard(ready, unsorted) }
        else if (::modelStatus.isInitialized) modelStatus.text = statusText(ready)
    }

    private fun statusText(ready: Boolean): String = when {
        SmartSorting.busy && SmartSorting.phase == SmartSorting.Phase.DOWNLOADING -> {
            val b = SmartSorting.bytes; val t = SmartSorting.total
            if (t > 0) "Downloading · ${b * 100 / t}% (${b / 1_000_000} of ${t / 1_000_000} MB). It keeps going if you leave the app."
            else "Downloading · ${b / 1_000_000} MB. It keeps going if you leave the app."
        }
        SmartSorting.busy && SmartSorting.phase == SmartSorting.Phase.SORTING ->
            "Sorting ${SmartSorting.sortDone} of ${SmartSorting.sortTotal} payments on this phone…"
        SmartSorting.busy -> "Starting…"
        ready -> "On · uses ${"%.1f".format(ModelStore.file(this).length() / 1e9)} GB on this phone"
        SmartSorting.phase == SmartSorting.Phase.FAILED -> "Stopped: ${SmartSorting.error ?: "something went wrong."}"
        ModelStore.partialBytes(this) > 0 -> "Paused at ${ModelStore.partialBytes(this) / 1_000_000} MB. It continues from there."
        else -> "Off · not downloaded yet"
    }

    private fun buildModelCard(ready: Boolean, unsorted: Int) {
        val prefs = app.prefs
        modelCard.removeAllViews()
        modelStatus = label(statusText(ready), 14f, if (SmartSorting.phase == SmartSorting.Phase.FAILED && !ready && !SmartSorting.busy) Palette.inkRed else Palette.muted)
        val full = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        modelCard.apply {
            addView(label("Smart sorting", 17f, bold = true))
            addView(label("Sorts payments the built-in rules don't know, and reads unusual statement layouts. It runs fully on this phone. One-time 1.6 GB download; works best on phones with 6 GB of memory or more.", 14f, Palette.muted), lp().apply { topMargin = dp(4) })
            addView(modelStatus, lp().apply { topMargin = dp(8) })
            val actions = hbox()
            when {
                SmartSorting.busy -> actions.addView(button("Stop") { SmartSortingService.stop(this@SettingsActivity); toast("Stopping…") }, full)
                !ready -> {
                    val partial = ModelStore.partialBytes(this@SettingsActivity) > 0
                    actions.addView(primaryButton(if (partial || SmartSorting.phase == SmartSorting.Phase.FAILED) "Continue download" else "Download") { startDownload() }, full)
                    actions.addView(button("Import file") { pickModel() }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
                }
                unsorted > 0 -> actions.addView(primaryButton(if (unsorted == 1) "Sort 1 payment now" else "Sort $unsorted payments now") {
                    startSmartSorting(this@SettingsActivity, SmartSortingService.ACTION_SORT)?.let { toast("Couldn't start: $it") }
                    shownKey = ""
                }, full)
            }
            if (actions.childCount > 0) addView(actions, lp().apply { topMargin = dp(8) })

            val undo = SmartSorting.undoCount(this@SettingsActivity)
            if (!SmartSorting.busy && undo > 0) addView(hbox().apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                val txt = if (SmartSorting.lastSorted >= 0) "Last run sorted ${SmartSorting.lastSorted} of ${SmartSorting.lastConsidered} payments." else "Smart sorting changed $undo payments last time."
                addView(label(txt, 13f, Palette.muted), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(label("Undo", 14f, Palette.periwinkleDeep, bold = true).apply {
                    setPadding(dp(12), dp(8), 0, dp(8))
                    setOnClickListener {
                        scope.launch {
                            val n = withContext(Dispatchers.IO) { SmartSorting.undo(this@SettingsActivity) }
                            toast(if (n == 1) "Put 1 payment back." else "Put $n payments back.")
                            shownKey = ""; refreshModelCard()
                        }
                    }
                })
            }, lp().apply { topMargin = dp(6) })

            addView(switch("Sort payments the rules don't know", prefs.aiCategories) { prefs.aiCategories = it })
            addView(switch("Read statement layouts the app doesn't recognise", prefs.aiParsing) { prefs.aiParsing = it })
            val urlField = EditText(this@SettingsActivity).apply { setText(prefs.modelUrl); textSize = 12f; setSingleLine() }
            val adv = vbox().apply { visibility = android.view.View.GONE }
            adv.addView(label("Model source (change only if the file has moved)", 13f, Palette.muted), lp().apply { topMargin = dp(8) })
            adv.addView(urlField)
            adv.addView(button("Save source") { prefs.modelUrl = urlField.text.toString().trim(); toast("Saved") })
            adv.addView(label("Model: Qwen2.5 1.5B Instruct, 8-bit, for MediaPipe", 13f, Palette.muted), lp().apply { topMargin = dp(6) })
            if (ready && !SmartSorting.busy) adv.addView(button("Remove smart sorting (frees 1.6 GB)") {
                confirm("Remove the model from this phone? Your categories stay as they are.") {
                    ModelStore.delete(this@SettingsActivity); SmartSorting.clearUndo(this@SettingsActivity); shownKey = ""; refreshModelCard()
                }
            }.apply { setTextColor(Palette.inkRed) }, lp().apply { topMargin = dp(8) })
            addView(label("Advanced ›", 14f, Palette.periwinkleDeep, bold = true).apply {
                setPadding(0, dp(12), 0, dp(4))
                setOnClickListener { adv.visibility = if (adv.visibility == android.view.View.GONE) android.view.View.VISIBLE else android.view.View.GONE }
            })
            addView(adv)
        }
    }

    private fun startDownload() {
        val err = startSmartSorting(this, SmartSortingService.ACTION_DOWNLOAD)
        if (err != null) AlertDialog.Builder(this).setTitle("The download couldn't start").setMessage("$err\n\nYou can also copy the model file to the phone yourself and use Import file.")
            .setPositiveButton("OK", null).show()
        else toast("Downloading in the background. You'll see progress here and in your notifications.")
        shownKey = ""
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

    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()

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
            shownKey = ""; refreshModelCard()
            if (err != null) AlertDialog.Builder(this@SettingsActivity).setMessage("Couldn't copy the file: ${err.message}").setPositiveButton("OK", null).show()
        }
    }

    companion object { private const val REQ_MODEL = 42 }
}
