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

        // ---- Accounts and statements
        val accounts = app.db.accounts()
        val statements = app.db.statements()
        content.addView(card().apply {
            addView(label("Accounts & statements", 17f, bold = true))
            if (statements.isEmpty()) addView(label("None yet. Each statement you add is saved under a bank account, so you can look at one account or all of them together.", 13f, Palette.muted))
            else addView(label("Tap an account to rename it, or a statement to move or delete it.", 13f, Palette.muted))
            for (a in accounts) {
                val mine = statements.filter { it.accountId == a.id }
                addView(hbox().apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(12), 0, dp(4))
                    addView(avatar(a.name, Palette.periwinkle, 34))
                    addView(vbox().apply {
                        setPadding(dp(10), 0, 0, 0)
                        addView(label(a.name, 15f, bold = true))
                        val detail = listOfNotNull(a.bank?.takeIf { !a.name.contains(it) }, a.last4?.takeIf { !a.name.contains(it) }?.let { "••$it" }, "${mine.size} statement${if (mine.size == 1) "" else "s"}")
                        addView(label(detail.joinToString(" · "), 13f, Palette.muted))
                    }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    setOnClickListener { accountActions(a, mine.sumOf { it.count }) }
                })
                mine.forEach { st ->
                    addView(label("${st.rangeLabel()}\n${st.count} transactions · ${st.name}", 13.5f).apply {
                        setPadding(dp(44), dp(6), 0, dp(6))
                        maxLines = 2
                        setOnClickListener { statementActions(st, accounts) }
                    })
                }
            }
            statements.filter { st -> accounts.none { it.id == st.accountId } }.forEach { st ->
                addView(label("${st.rangeLabel()}\n${st.count} transactions · ${st.name}", 13.5f).apply {
                    setPadding(0, dp(8), 0, dp(8))
                    setOnClickListener { statementActions(st, accounts) }
                })
            }
        }, lp().apply { topMargin = dp(12) })

        // ---- Data
        content.addView(card().apply {
            addView(label("Privacy & data", 17f, bold = true))
            addView(label("Statements, transactions and rules are stored only in this app's private storage. Nothing is uploaded; the internet is used only to download the model.", 13f, Palette.muted))
            addView(button("Delete all data") { confirm("Delete all statements, transactions and rules? This can't be undone.") { app.db.deleteAll(); app.period = null; app.viewScope = ViewScope(); render() } }.apply { setTextColor(Palette.inkRed) }, lp().apply { topMargin = dp(8) })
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
                addView(label("$txt Check them ›", 13f, Palette.periwinkleDeep).apply {
                    setOnClickListener { startActivity(Intent(this@SettingsActivity, ReviewActivity::class.java).putExtra(ReviewActivity.EXTRA_SMART, true)) }
                }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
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

            if (ready && !SmartSorting.busy) addView(button("Test smart sorting") { testSorting() }, lp().apply { topMargin = dp(6) })
            addView(switch("Sort payments the rules don't know", prefs.aiCategories) { prefs.aiCategories = it })
            addView(switch("Read statement layouts the app doesn't recognise", prefs.aiParsing) { prefs.aiParsing = it })
            val urlField = EditText(this@SettingsActivity).apply { setText(prefs.modelUrl); textSize = 12f; setSingleLine() }
            val adv = vbox().apply { visibility = android.view.View.GONE }
            adv.addView(label("Model source (change only if the file has moved)", 13f, Palette.muted), lp().apply { topMargin = dp(8) })
            adv.addView(urlField)
            adv.addView(button("Save source") { prefs.modelUrl = urlField.text.toString().trim(); toast("Saved") })
            adv.addView(label("Model: Qwen2.5 1.5B Instruct, 8-bit, for MediaPipe", 13f, Palette.muted), lp().apply { topMargin = dp(6) })
            adv.addView(button("Show the last run's answers") {
                val log = SmartSortLog.read(this@SettingsActivity).ifBlank { "No run yet." }
                AlertDialog.Builder(this@SettingsActivity).setTitle("Last smart sorting run")
                    .setView(ScrollView(this@SettingsActivity).apply { addView(label(log, 12f).apply { setPadding(dp(20), dp(8), dp(20), dp(8)); setTextIsSelectable(true) }) })
                    .setPositiveButton("OK", null).setNeutralButton("Copy") { _, _ -> copy(log) }.show()
            }, lp().apply { topMargin = dp(6) })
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

    /** Asks the model about a few made-up shops and shows exactly what it answered, how long it took, and what the app read. */
    private fun testSorting() {
        val samples = listOf(
            "UPI/P2M/100000000001/FROSTY ICE CREAMS/UPI/Sample Bank" to 12000L,
            "UPI/P2M/100000000002/SUNRISE RICE TRADERS/UPI/Sample Bank" to 64000L,
            "UPI/P2M/100000000003/METRO BAZAAR 3/UPI/Sample Bank" to 48000L,
            "UPI/P2M/100000000004/LAKEVIEW PHARMA/UPI/Sample Bank" to 30000L,
            "UPI/P2M/100000000005/PIXEL MOBILES/UPI/Sample Bank" to 129900L,
            "UPI/P2A/100000000006/K MOHAN/UPI/Sample Bank" to 500000L,
        )
        val items = samples.mapIndexed { i, (d, a) -> com.pocketledger.core.LlmPrompts.Item(i + 1, com.pocketledger.core.LlmPrompts.shortLabel(d), com.pocketledger.core.Direction.DEBIT, a) }
        scope.launch {
            val busy = BusyDialog(this@SettingsActivity, "Testing smart sorting")
            busy.show(); busy.update("Asking about 6 made-up payees. The first run loads the model, so it can take a minute.")
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val out = StringBuilder()
                    for (plain in listOf(false, true)) {
                        val prompt = if (plain) com.pocketledger.core.LlmPrompts.categorizePlain(items) else com.pocketledger.core.LlmPrompts.categorize(items)
                        val t0 = System.currentTimeMillis()
                        val answer = Qwen.generate(this@SettingsActivity, prompt)
                        val secs = (System.currentTimeMillis() - t0) / 1000.0
                        val read = com.pocketledger.core.LlmPrompts.parseCategories(answer, items)
                        out.append(if (plain) "Asked as plain text" else "Asked in chat format").append(" · ${"%.1f".format(secs)} s · read ${read.size} of ${items.size}\n")
                        items.forEach { out.append("  ${it.description} → ${read[it.id]?.label ?: "(not read)"}\n") }
                        out.append("Model's answer:\n").append(answer.trim().take(800)).append("\n\n")
                    }
                    out.toString()
                }
            }
            busy.dismiss()
            val text = res.getOrElse { "Smart sorting couldn't run: ${it.message}" }
            AlertDialog.Builder(this@SettingsActivity).setTitle("Smart sorting test")
                .setView(ScrollView(this@SettingsActivity).apply { addView(label(text, 12.5f).apply { setPadding(dp(20), dp(8), dp(20), dp(8)); setTextIsSelectable(true) }) })
                .setPositiveButton("OK", null).setNeutralButton("Copy") { _, _ -> copy(text) }.show()
        }
    }

    private fun startDownload() {
        val err = startSmartSorting(this, SmartSortingService.ACTION_DOWNLOAD)
        if (err != null) AlertDialog.Builder(this).setTitle("The download couldn't start").setMessage("$err\n\nYou can also copy the model file to the phone yourself and use Import file.")
            .setPositiveButton("OK", null).show()
        else toast("Downloading in the background. You'll see progress here and in your notifications.")
        shownKey = ""
    }

    private fun accountActions(a: Account, txns: Int) {
        AlertDialog.Builder(this).setTitle(a.name)
            .setItems(arrayOf("Rename", "Delete this account and its $txns transactions")) { _, which ->
                if (which == 0) {
                    val field = EditText(this).apply { setText(a.name); setSingleLine(); selectAll() }
                    AlertDialog.Builder(this).setTitle("Rename account")
                        .setView(vbox(20).apply { addView(field) })
                        .setPositiveButton("Save") { _, _ -> app.db.renameAccount(a.id, field.text.toString()); render() }
                        .setNegativeButton("Cancel", null).show()
                } else confirm("Delete ${a.name} with its statements and $txns transactions? This can't be undone.") {
                    app.db.deleteAccount(a.id); render()
                }
            }.show()
    }

    private fun statementActions(st: StatementInfo, accounts: List<Account>) {
        val others = accounts.filter { it.id != st.accountId }
        val opts = others.map { "Move to ${it.name}" } + "Move to a new account" + "Delete this statement"
        AlertDialog.Builder(this).setTitle(st.rangeLabel())
            .setItems(opts.toTypedArray()) { _, which ->
                when {
                    which < others.size -> { app.db.moveStatement(st.id, others[which].id); app.db.dropEmptyAccounts(); render() }
                    which == others.size -> {
                        val field = EditText(this).apply { setText("Account ${accounts.size + 1}"); setSingleLine(); selectAll() }
                        AlertDialog.Builder(this).setTitle("New account")
                            .setView(vbox(20).apply { addView(field) })
                            .setPositiveButton("Move") { _, _ ->
                                val id = app.db.addAccount(field.text.toString(), null, null)
                                app.db.moveStatement(st.id, id); app.db.dropEmptyAccounts(); render()
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                    else -> confirm("Delete the statement for ${st.rangeLabel()} and its ${st.count} transactions?") { app.db.deleteStatement(st.id); render() }
                }
            }.show()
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
