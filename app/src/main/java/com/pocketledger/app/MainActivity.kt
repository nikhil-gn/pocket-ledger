package com.pocketledger.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Direction
import com.pocketledger.core.Granularity
import com.pocketledger.core.LedgerEntry
import com.pocketledger.core.Period
import com.pocketledger.core.PeriodView
import com.pocketledger.core.RecurringDetector
import com.pocketledger.core.TxnType
import com.pocketledger.core.needsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth

/** Home: pick a period, see Money in and Money out split into their types, then spend by category. */
class MainActivity : BaseActivity() {

    private lateinit var content: LinearLayout
    /** Title and period switch, pinned above the scrolling cards so the period stays in view. */
    private lateinit var header: LinearLayout
    private lateinit var scroll: ScrollView
    private var rows: List<StoredTxn> = emptyList()
    private var entries: List<LedgerEntry> = emptyList()
    private var showAllCategories = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.bg
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        content = vbox().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        scroll = ScrollView(this).apply { addView(content) }
        header = vbox().apply { setBackgroundColor(Palette.bg); setPadding(0, 0, 0, dp(6)); elevation = dp(2).toFloat() }
        val root = vbox().apply { setBackgroundColor(Palette.bg) }
        root.addView(header)
        root.addView(scroll, lp(h = 0, weight = 1f))
        root.addView(bottomNav(Tab.HOME))
        setContentView(root)
        showLastCrash()
        handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIncoming(intent) }
    override fun onResume() { super.onResume(); reload() }

    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        }
        if (uri != null) { intent.action = Intent.ACTION_MAIN; importAll(listOf(uri to null)) }
    }

    private fun showLastCrash() {
        val text = CrashLog.takeLast(this) ?: return
        AlertDialog.Builder(this)
            .setTitle("Pocket Ledger closed unexpectedly last time")
            .setMessage("Sorry about that. You can copy the technical details and send them over so it can be fixed. They contain no statement data.\n\n" + text.take(600))
            .setPositiveButton("Copy details") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Pocket Ledger crash", text))
            }
            .setNegativeButton("Dismiss", null).show()
    }

    override fun reload() {
        scope.launch {
            checkScope()
            val scopeNow = app.viewScope
            val everything = withContext(Dispatchers.IO) { app.db.all() }
            rows = everything.filter { scopeNow.matches(it) }
            if (rows.isEmpty() && everything.isNotEmpty()) { app.viewScope = ViewScope(); app.period = null; rows = everything }
            entries = rows.map { it.entry() }
            render()
        }
    }

    private fun currentPeriod(): Period {
        val latest = entries.maxOfOrNull { it.txn.date } ?: LocalDate.now()
        val p = app.period ?: Period.of(Granularity.MONTH, latest)
        app.period = p
        return p
    }

    private fun setPeriod(p: Period) { app.period = p; render() }

    private fun render() {
        content.removeAllViews()
        header.removeAllViews()
        if (entries.isEmpty()) { header.visibility = View.GONE; renderWelcome(); return }
        header.visibility = View.VISIBLE
        header.addView(topBar("Pocket Ledger", "+" to { pickPdf() }))
        val controls = vbox().apply { setPadding(dp(16), 0, dp(16), 0) }
        header.addView(controls)
        scopeChipText()?.let { t ->
            controls.addView(chip("$t ▾", !app.viewScope.isAll) { pickScope { reload() } }.apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }

        val sample = app.db.statements().let { s -> s.isNotEmpty() && s.all { it.name == SAMPLE_NAME } }
        if (sample) content.addView(card().apply {
            background = rounded(Palette.butterSoft, 16f)
            addView(label("You're looking at a made-up sample statement.", 14f, bold = true))
            addView(hbox().apply {
                addView(primaryButton("Add my statement") { pickPdf() }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(button("Remove sample") { removeSample() }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
            }, lp().apply { topMargin = dp(8) })
        }, lp().apply { topMargin = dp(8); bottomMargin = dp(2) })

        val period = currentPeriod()
        val g = Granularity.entries
        controls.addView(segmented(g.map { it.label }, g.indexOf(period.granularity)) { i ->
            val anchor = period.start ?: entries.maxOf { it.txn.date }
            setPeriod(Period.of(g[i], anchor))
        })
        if (period.granularity != Granularity.ALL) {
            controls.addView(hbox().apply {
                setPadding(0, dp(10), 0, dp(4))
                addView(stepper("‹", "Earlier") { setPeriod(period.shift(-1)) })
                addView(label(period.label, 17f, bold = true).apply { gravity = Gravity.CENTER }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(stepper("›", "Later") { setPeriod(period.shift(1)) })
            })
        } else {
            val first = entries.minOf { it.txn.date }; val last = entries.maxOf { it.txn.date }
            controls.addView(label("All saved transactions · ${YearMonth.from(first).format(mfmt)} to ${YearMonth.from(last).format(mfmt)}", 14f, Palette.muted).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(4))
            })
        }

        val v = PeriodView(entries, period)
        if (v.entries.isEmpty()) {
            content.addView(card().apply {
                addView(label("Nothing saved for ${period.label}.", 15f, bold = true))
                addView(label("Add that statement, or step to another period.", 14f, Palette.muted))
                addView(primaryButton("Add statement") { pickPdf() }, lp().apply { topMargin = dp(10) })
            }, lp().apply { topMargin = dp(8) })
            renderTrend(v, period)
            return
        }

        content.addView(directionCard("Money in", Direction.CREDIT, v, period), lp().apply { topMargin = dp(8) })
        content.addView(directionCard("Money out", Direction.DEBIT, v, period), lp().apply { topMargin = dp(10) })

        val earned = v.total(TxnType.EARNINGS); val spent = v.total(TxnType.SPEND)
        if (earned > 0) {
            val kept = earned - spent
            content.addView(label(if (kept >= 0) "You kept ${fmtMoney(kept)} of your earnings after spending." else "You spent ${fmtMoney(-kept)} more than you earned.", 14f, if (kept >= 0) Palette.inkGreen else Palette.text).apply {
                setPadding(dp(4), dp(10), dp(4), 0)
            })
        }

        val unsorted = rows.count { needsCategory(it.category, it.source) && period.contains(it.txn.date) }
        if (unsorted > 0) content.addView(card().apply {
            background = rounded(Palette.butterSoft, 16f)
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(vbox().apply {
                addView(label(if (unsorted == 1) "1 payment in ${period.label} needs a category" else "$unsorted payments in ${period.label} need a category", 15f, bold = true))
                val sorting = SmartSorting.busy && SmartSorting.phase == SmartSorting.Phase.SORTING
                addView(label(if (sorting) "Smart sorting is on it: ${SmartSorting.sortDone} of ${SmartSorting.sortTotal} payments so far." else "Tap to sort them by payee, biggest first. Your answers are remembered.", 13f, Palette.muted))
                if (sorting) addView(label("Sort later", 14f, Palette.periwinkleDeep, bold = true).apply {
                    setPadding(0, dp(8), dp(16), dp(2))
                    setOnClickListener { SmartSortingService.stop(this@MainActivity); text = "Stopping after this batch…" }
                })
            }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label("›", 22f, Palette.inkAmber, bold = true))
            setOnClickListener { startActivity(Intent(this@MainActivity, ReviewActivity::class.java)) }
        }, lp().apply { topMargin = dp(10) })

        val cats = v.byCategory(TxnType.SPEND)
        if (cats.isNotEmpty()) content.addView(card().apply {
            addView(hbox().apply {
                addView(label("Spend by category", 16f, bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(label(fmtMoney(spent), 14f, Palette.muted))
            })
            val total = cats.sumOf { it.totalMinor }.coerceAtLeast(1)
            val shown = if (showAllCategories) cats else cats.take(5)
            shown.forEach { c ->
                addView(hbox().apply {
                    setPadding(0, dp(10), 0, dp(2))
                    addView(avatar(c.category.label, Palette.forCategory(c.category), 34))
                    addView(vbox().apply {
                        setPadding(dp(10), 0, dp(8), 0)
                        addView(label(c.category.label, 15f, bold = true))
                        addView(label("${c.totalMinor * 100 / total}% · ${c.count} payment${if (c.count == 1) "" else "s"}", 13f, Palette.muted))
                    }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(label(fmtMoney(c.totalMinor), 15f, bold = true))
                    setOnClickListener { openActivity(period, direction = Direction.DEBIT, type = TxnType.SPEND, category = c.category) }
                })
            }
            if (cats.size > 5) addView(label(if (showAllCategories) "Show fewer" else "${cats.size - 5} more categories ›", 14f, Palette.periwinkleDeep, bold = true).apply {
                setPadding(0, dp(12), 0, dp(2))
                setOnClickListener { showAllCategories = !showAllCategories; render() }
            })
        }, lp().apply { topMargin = dp(10) })

        renderTrend(v, period)
        renderRecurring()

        val statements = rows.map { it.statementId }.distinct().size
        content.addView(label("${entries.size} transactions from $statements statement${if (statements == 1) "" else "s"}. Everything stays on this phone.", 13f, Palette.muted).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0)
        })
    }

    private var showAllRecurring = false

    /** Payments that go out about once a month, from everything in view (not just this period). */
    private fun renderRecurring() {
        val rec = RecurringDetector.find(entries)
        if (rec.isEmpty()) return
        val dayFmt = java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)
        content.addView(card().apply {
            addView(label("Recurring payments", 16f, bold = true))
            addView(label("Paid about once a month, for about the same amount", 13f, Palette.muted))
            val bills = rec.filter { it.type == TxnType.SPEND }
            val moved = rec.filter { it.type != TxnType.SPEND }
            fun section(title: String, list: List<com.pocketledger.core.RecurringPayment>) {
                if (list.isEmpty()) return
                addView(hbox().apply {
                    setPadding(0, dp(14), 0, 0)
                    addView(label(title, 14f, Palette.muted, bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(label("${fmtMoney(list.sumOf { it.typicalMinor })} a month", 14f, Palette.muted))
                })
                (if (showAllRecurring) list else list.take(4)).forEach { r -> recurringRow(this, r, dayFmt) }
            }
            section("Bills & subscriptions", bills)
            section("Transfers & savings", moved)
            val hidden = (bills.size - 4).coerceAtLeast(0) + (moved.size - 4).coerceAtLeast(0)
            if (hidden > 0 || showAllRecurring) addView(label(if (showAllRecurring) "Show fewer" else "$hidden more ›", 14f, Palette.periwinkleDeep, bold = true).apply {
                setPadding(0, dp(12), 0, dp(2))
                setOnClickListener { showAllRecurring = !showAllRecurring; render() }
            })
        }, lp().apply { topMargin = dp(10) })
    }

    private fun recurringRow(parent: LinearLayout, r: com.pocketledger.core.RecurringPayment, dayFmt: java.time.format.DateTimeFormatter) {
        parent.apply {
            run {
                addView(hbox().apply {
                    setPadding(0, dp(10), 0, dp(2))
                    addView(avatar(r.payee, Palette.forCategory(r.category), 34))
                    addView(vbox().apply {
                        setPadding(dp(10), 0, dp(8), 0)
                        addView(label(r.payee, 15f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                        addView(label("${r.category.label} · next around ${r.nextDate.format(dayFmt)}", 13f, Palette.muted))
                    }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(label(fmtMoney(r.typicalMinor), 15f, bold = true))
                    setOnClickListener {
                        startActivity(Intent(this@MainActivity, TransactionsActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                            .putExtra(TransactionsActivity.EXTRA_GRAN, Granularity.ALL.name)
                            .putExtra(TransactionsActivity.EXTRA_QUERY, r.payee))
                    }
                })
            }
        }
    }

    private fun renderTrend(v: PeriodView, period: Period) {
        val monthly = if (period.granularity == Granularity.MONTH) {
            // The selected month with the five before it.
            val m = YearMonth.from(period.start!!)
            (5 downTo 0).map { k -> m.minusMonths(k.toLong()) }.map { ym ->
                ym to entries.filter { YearMonth.from(it.txn.date) == ym && PeriodView.typeOf(it) == TxnType.SPEND }.sumOf { it.txn.amountMinor }
            }
        } else v.monthlySpend()
        if (monthly.isEmpty() || monthly.all { it.second == 0L }) return
        val sel = if (period.granularity == Granularity.MONTH) YearMonth.from(period.start!!) else null
        content.addView(card().apply {
            addView(label(if (period.granularity == Granularity.MONTH) "Spend, last 6 months" else "Spend by month", 16f, bold = true))
            addView(label("Tap a month to open it", 13f, Palette.muted))
            addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(SpendColumnsView(this@MainActivity, monthly, sel) { ym -> setPeriod(Period.of(Granularity.MONTH, ym.atDay(1))) })
            }, lp().apply { topMargin = dp(8) })
        }, lp().apply { topMargin = dp(10) })
    }

    private fun directionCard(title: String, d: Direction, v: PeriodView, period: Period): View = card().apply {
        val total = v.total(d)
        addView(hbox().apply {
            addView(label(title, 15f, Palette.muted), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label(fmtMoney(total), 24f, if (d == Direction.CREDIT) Palette.inkGreen else Palette.text, bold = true))
            setOnClickListener { openActivity(period, direction = d) }
        })
        val types = v.byType(d)
        addView(StackBarView(this@MainActivity, types.map { it.totalMinor to Palette.forType(it.type) }), lp().apply { topMargin = dp(10); bottomMargin = dp(4) })
        types.forEach { t ->
            addView(hbox().apply {
                setPadding(0, dp(8), 0, dp(2))
                addView(View(this@MainActivity).apply { background = rounded(Palette.forType(t.type), 4f) }, lp(dp(12), dp(12)))
                addView(label(t.type.label, 15f).apply { setPadding(dp(10), 0, 0, 0) }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(label(if (t.count == 0) "–" else fmtMoney(t.totalMinor), 15f, if (t.count == 0) Palette.muted else Palette.text, bold = t.count > 0))
                if (t.count > 0) setOnClickListener { openActivity(period, direction = d, type = t.type) }
            })
        }
    }

    private fun stepper(text: String, desc: String, onClick: () -> Unit) = label(text, 24f, Palette.periwinkleDeep, bold = true).apply {
        gravity = Gravity.CENTER
        contentDescription = desc
        background = rounded(Palette.soft, 12f)
        layoutParams = lp(dp(48), dp(44))
        setOnClickListener { onClick() }
    }

    private fun openActivity(period: Period, direction: Direction? = null, type: TxnType? = null, category: Category? = null, unsortedOnly: Boolean = false) {
        startActivity(Intent(this, TransactionsActivity::class.java).apply {
            putExtra(TransactionsActivity.EXTRA_GRAN, period.granularity.name)
            period.start?.let { putExtra(TransactionsActivity.EXTRA_START, it.toString()) }
            direction?.let { putExtra(TransactionsActivity.EXTRA_DIRECTION, it.name) }
            type?.let { putExtra(TransactionsActivity.EXTRA_TYPE, it.name) }
            category?.let { putExtra(TransactionsActivity.EXTRA_CATEGORY, it.name) }
            putExtra(TransactionsActivity.EXTRA_UNSORTED, unsortedOnly)
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
    }

    private fun removeSample() {
        app.db.statements().filter { it.name == SAMPLE_NAME }.forEach { app.db.deleteStatement(it.id) }
        app.period = null
        reload()
    }

    /** First launch: one promise, one action, and a way to try it with made-up data. */
    private fun renderWelcome() {
        content.addView(vbox().apply {
            setPadding(dp(8), dp(28), dp(8), 0)
            addView(FrameLayout(this@MainActivity).apply {
                background = rounded(Color.parseColor("#EEF0FF"), 24f)
                addView(vbox(14).apply {
                    background = rounded(Color.WHITE, 14f)
                    for (w in listOf(70, 92, 60, 84, 50)) addView(View(this@MainActivity).apply { background = rounded(Palette.line, 4f) }, lp(dp(w * 14 / 10), dp(7)).apply { bottomMargin = dp(9) })
                }, FrameLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(24); topMargin = dp(28) })
                addView(vbox(12).apply {
                    background = rounded(Palette.periwinkle, 16f)
                    addView(label("March spend", 12f, Color.parseColor("#1E2466")))
                    addView(label("₹62,340", 20f, Color.parseColor("#1E2466"), bold = true))
                    addView(StackBarView(this@MainActivity, listOf(40L to Palette.peach, 25L to Palette.mint, 35L to Palette.lavender)), lp().apply { topMargin = dp(6) })
                }, FrameLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { rightMargin = dp(20); bottomMargin = dp(22) })
            }, lp(h = dp(230)))
            addView(label("See where your money goes.", 28f, bold = true), lp().apply { topMargin = dp(26) })
            addView(label("Add a bank statement PDF. It's read on this phone and never uploaded anywhere.", 16f, Palette.muted), lp().apply { topMargin = dp(8) })
            addView(label("🔒 Works offline  ·  Any Indian bank's PDF", 14f, Palette.muted), lp().apply { topMargin = dp(12) })
            addView(primaryButton("Add a bank statement") { pickPdf() }, lp(h = dp(52)).apply { topMargin = dp(28) })
            addView(button("Try with a made-up sample first") { importSample() }, lp(h = dp(50)).apply { topMargin = dp(10) })
            addView(label("Tip: in your email app, open the statement and tap Share → Pocket Ledger.", 13f, Palette.muted).apply { gravity = Gravity.CENTER }, lp().apply { topMargin = dp(18) })
        })
    }

    companion object {
        private val mfmt = java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH)
    }
}
