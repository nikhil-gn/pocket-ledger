package com.pocketledger.app

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Direction
import com.pocketledger.core.PayeeParser
import com.pocketledger.core.needsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sorting by payee, biggest amounts first. One tap sorts every payment to a payee and teaches a rule.
 * In smart mode it lists what smart sorting chose, to keep or change.
 */
class ReviewActivity : BaseActivity() {

    private data class PayeeGroup(val key: String, val name: String, val method: String, val merchant: Boolean?, val rows: List<StoredTxn>) {
        val total get() = rows.sumOf { it.txn.amountMinor }
        val direction get() = rows.first().txn.direction
        val current get() = rows.groupingBy { it.category }.eachCount().maxByOrNull { it.value }!!.key
    }

    private var smart = false
    private lateinit var list: LinearLayout
    private lateinit var intro: TextView
    private lateinit var undoBar: LinearLayout
    private lateinit var undoText: TextView
    private var undoAction: (() -> Unit)? = null
    private val hideUndo = Runnable { undoBar.visibility = View.GONE; undoAction = null }
    private var groups: List<PayeeGroup> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        smart = intent.getBooleanExtra(EXTRA_SMART, false)
        window.statusBarColor = Palette.bg
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val root = vbox().apply { setBackgroundColor(Palette.bg) }
        root.addView(topBar(if (smart) "Check smart sorting" else "Sort by payee"))
        intro = label("", 14f, Palette.muted).apply { setPadding(dp(20), 0, dp(20), dp(8)) }
        root.addView(intro)
        list = vbox().apply { setPadding(dp(16), 0, dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, lp(h = 0, weight = 1f))
        undoText = label("", 14f, android.graphics.Color.WHITE)
        undoBar = hbox().apply {
            visibility = View.GONE
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(Palette.text, 14f)
            setPadding(dp(16), dp(6), dp(8), dp(6))
            addView(undoText, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label("Undo", 15f, Palette.periwinkle, bold = true).apply {
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { undoAction?.invoke(); removeCallbacks(hideUndo); hideUndo.run() }
            })
        }
        root.addView(undoBar, lp().apply { leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(10) })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); reload() }

    override fun reload() {
        scope.launch {
            val sc = app.viewScope
            val rows = withContext(Dispatchers.IO) { app.db.all() }.filter { sc.matches(it) }
                .filter { if (smart) it.source == CategorySource.AI else needsCategory(it.category, it.source) }
            groups = rows.groupBy { it.merchant.ifBlank { it.txn.description } to it.txn.direction }.map { (k, g) ->
                val p = PayeeParser.parse(g.last().txn.description)
                val how = when (p.merchant) { true -> "UPI to shop"; false -> "UPI to person"; null -> p.method }
                PayeeGroup(k.first, p.name, how, p.merchant, g)
            }.sortedByDescending { it.total }
            render()
        }
    }

    private fun render() {
        list.removeAllViews()
        val payments = groups.sumOf { it.rows.size }
        intro.text = when {
            groups.isEmpty() && smart -> "Nothing to check. Payments that smart sorting places show up here until you keep or change them."
            groups.isEmpty() -> "Every payment has a category."
            smart -> "Smart sorting chose these for $payments payments to ${groups.size} payees. Keep what's right and change the rest; either way it's remembered."
            else -> "$payments payments to ${groups.size} payees need a category, biggest first. One tap sorts every payment to that payee, now and in later statements."
        }
        if (smart && groups.isNotEmpty()) list.addView(primaryButton("Keep all ${groups.size}") {
            val all = groups
            scope.launch {
                val snaps = withContext(Dispatchers.IO) { all.flatMap { g -> teach(g, g.current) } }
                reload()
                showUndo("Kept ${all.size} payees") { scope.launch { withContext(Dispatchers.IO) { undoAll(snaps) }; reload() } }
            }
        }, lp().apply { bottomMargin = dp(10) })
        groups.forEach { g -> list.addView(card(g), lp().apply { bottomMargin = dp(10) }) }
    }

    private fun card(g: PayeeGroup): View = card().apply {
        addView(hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(avatar(g.name, Palette.forCategory(g.current), 38))
            addView(vbox().apply {
                setPadding(dp(12), 0, dp(8), 0)
                addView(label(g.name, 16f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(label("${g.method} · ${g.rows.size} payment${if (g.rows.size == 1) "" else "s"}" + if (smart) " · chose ${g.current.label}" else "", 13f, Palette.muted))
            }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label((if (g.direction == Direction.CREDIT) "+" else "") + fmtMoney(g.total), 15f, bold = true))
            setOnClickListener { showDetails(g) }
        })
        val picks = ArrayList<Pair<String, () -> Unit>>()
        if (smart) picks += "Keep ${g.current.label}" to { apply(g, g.current) }
        quickCategories(g).forEach { c -> picks += c.label to { apply(g, c) } }
        picks += "More…" to { pickAny(g) }
        addView(chipRow(picks.map { (t, f) -> chip(t, smart && t.startsWith("Keep")) { f() } }), lp().apply { topMargin = dp(10) })
    }

    private fun quickCategories(g: PayeeGroup): List<Category> {
        if (g.direction == Direction.CREDIT) return listOf(Category.INCOME, Category.REFUND, Category.TRANSFERS, Category.OWN_TRANSFER)
        val person = listOf(Category.HOUSEHOLD_HELP, Category.TRANSFERS, Category.OWN_TRANSFER)
        val shop = listOf(Category.GROCERIES, Category.FOOD, Category.SHOPPING, Category.HEALTH, Category.HOME)
        val list = if (g.merchant == false) person + shop.take(2) else shop + person.take(2)
        return list.filter { it != g.current || !smart }
    }

    private fun pickAny(g: PayeeGroup) {
        val opts = Category.shown.filter { it.allowedFor(g.direction) && it != Category.REVERSED }
        AlertDialog.Builder(this).setTitle(g.name)
            .setItems(opts.map { it.label }.toTypedArray()) { _, i -> apply(g, opts[i]) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showDetails(g: PayeeGroup) {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)
        val text = g.rows.sortedByDescending { it.txn.date }.take(6).joinToString("\n\n") {
            "${it.txn.date.format(fmt)} · ${fmtMoney(it.txn.amountMinor)}\n${it.txn.description}"
        } + if (g.rows.size > 6) "\n\n…and ${g.rows.size - 6} more" else ""
        AlertDialog.Builder(this).setTitle("${g.name}: from your statement").setMessage(text).setPositiveButton("OK", null).show()
    }

    /** Sets every payment to this payee and saves a rule. Returns what it changed, for Undo. */
    private fun teach(g: PayeeGroup, c: Category): List<Pair<String, List<CategorySnapshot>>> {
        val db = app.db
        val before = g.rows.map { CategorySnapshot(it.id, it.category, it.source) } + db.snapshotForLearn(g.key, c).filter { s -> g.rows.none { it.id == s.id } }
        val oldRule = db.rules()[g.key]
        db.learn(g.key, c)
        g.rows.forEach { db.setCategory(it.id, c, CategorySource.LEARNED) }
        return listOf((g.key + "\u0000" + (oldRule?.name ?: "")) to before)
    }

    private fun undoAll(snaps: List<Pair<String, List<CategorySnapshot>>>) {
        val db = app.db
        for ((k, before) in snaps) {
            db.restore(before)
            val (key, old) = k.split("\u0000").let { it[0] to it.getOrNull(1).orEmpty() }
            if (old.isEmpty()) db.deleteRule(key) else db.setRule(key, Category.valueOf(old))
        }
    }

    private fun apply(g: PayeeGroup, c: Category) {
        scope.launch {
            val snaps = withContext(Dispatchers.IO) { teach(g, c) }
            reload()
            showUndo("${g.name}: ${c.label}") { scope.launch { withContext(Dispatchers.IO) { undoAll(snaps) }; reload() } }
        }
    }

    private fun showUndo(text: String, action: () -> Unit) {
        undoBar.removeCallbacks(hideUndo)
        undoText.text = text
        undoAction = action
        undoBar.visibility = View.VISIBLE
        undoBar.postDelayed(hideUndo, 7000)
    }

    companion object { const val EXTRA_SMART = "smart" }
}
