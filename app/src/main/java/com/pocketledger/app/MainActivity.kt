package com.pocketledger.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import com.pocketledger.core.Category
import com.pocketledger.core.CategoryTotal
import com.pocketledger.core.Dashboard
import com.pocketledger.core.Direction
import com.pocketledger.core.Money
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Dashboard: totals, monthly in vs out, categories, and a category-by-month table. */
class MainActivity : Activity() {

    private val scope = MainScope()
    private lateinit var content: LinearLayout
    private var dashboard: Dashboard? = null
    private var period = 0 // index into periodOptions
    private var matrixDirection = Direction.DEBIT
    private val monthFmt = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
    private val shortFmt = DateTimeFormatter.ofPattern("MMM ''yy", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = vbox(12)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Palette.bg)
            addView(content)
        }
        setContentView(scroll)
        showLastCrash()
        handleIncoming(intent)
    }

    /** If the app crashed last time, say so once and let the person copy the details to send. */
    private fun showLastCrash() {
        val text = CrashLog.takeLast(this) ?: return
        AlertDialog.Builder(this)
            .setTitle("Pocket Ledger closed unexpectedly last time")
            .setMessage("Sorry about that. You can copy the technical details and send them over so it can be fixed. They contain no statement data.\n\n" + text.take(600))
            .setPositiveButton("Copy details") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Pocket Ledger crash", text))
                android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Dismiss", null)
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------ menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Import PDF").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, 2, 1, "Transactions").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, 3, 2, "Settings").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> pickPdf()
            2 -> startActivity(Intent(this, TransactionsActivity::class.java))
            3 -> startActivity(Intent(this, SettingsActivity::class.java))
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // ------------------------------------------------------------ import

    private fun pickPdf() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_PDF)
    }

    @Deprecated("Platform API; fine for this single-screen flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PDF || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        else data.data?.let { uris.add(it) }
        importAll(uris)
    }

    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
            else -> null
        }
        if (uri != null) {
            intent.action = Intent.ACTION_MAIN // don't re-import on rotation
            importAll(listOf(uri))
        }
    }

    private fun importAll(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val busy = BusyDialog(this@MainActivity, "Reading statement")
            busy.show()
            val summaries = ArrayList<String>()
            for (uri in uris) {
                var password: String? = null
                var wrong = false
                while (true) {
                    try {
                        val out = withContext(Dispatchers.IO) { StatementImporter(this@MainActivity).import(uri, password) { busy.update(it) } }
                        summaries.add(describe(out))
                        break
                    } catch (e: PasswordNeededException) {
                        busy.dismiss()
                        password = askPassword("This statement", wrong) ?: run { summaries.add("Skipped a password-protected file."); null }
                        if (password == null) break
                        wrong = true
                        busy.show()
                    } catch (e: Exception) {
                        summaries.add("Couldn't read a file: ${e.message ?: e.javaClass.simpleName}")
                        break
                    }
                }
            }
            busy.dismiss()
            reload()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Import finished")
                .setMessage(summaries.joinToString("\n\n"))
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun describe(o: StatementImporter.Outcome): String {
        if (o.found == 0) {
            val hint = if (!ModelStore.isReady(this)) " Downloading the Qwen model in Settings lets me try unusual layouts." else ""
            return "${o.fileName}: I couldn't find transactions in this file.$hint"
        }
        val sb = StringBuilder()
        sb.append("${o.fileName}: ${o.found} transactions")
        val from = o.result.fromDate; val to = o.result.toDate
        if (from != null && to != null) sb.append(" from ${from.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))} to ${to.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))}")
        sb.append(".")
        if (o.duplicates > 0) sb.append(" ${o.duplicates} were already saved from an earlier statement.")
        if (o.result.balanceComparable > 0) sb.append(" Running balance checks out on ${o.result.balanceMatched} of ${o.result.balanceComparable} rows.")
        if (o.aiLabelled > 0) sb.append(" Qwen labelled ${o.aiLabelled}.")
        o.notes.forEach { sb.append("\n• ").append(it) }
        return sb.toString()
    }

    // ------------------------------------------------------------ dashboard

    private fun reload() {
        scope.launch {
            val rows = withContext(Dispatchers.IO) { app.db.all() }
            dashboard = Dashboard(rows.map { it.entry() })
            render()
        }
    }

    private val periodOptions: List<Pair<String, Set<YearMonth>?>>
        get() {
            val months = dashboard?.months ?: emptyList()
            val list = ArrayList<Pair<String, Set<YearMonth>?>>()
            list.add("All months" to null)
            for (n in listOf(3, 6, 12)) if (months.size > n) list.add("Last $n months" to months.takeLast(n).toSet())
            months.reversed().forEach { list.add(it.format(monthFmt) to setOf(it)) }
            return list
        }

    private fun render() {
        content.removeAllViews()
        val d = dashboard
        if (d == null || d.entries.isEmpty()) {
            renderEmpty(); return
        }
        val options = periodOptions
        if (period >= options.size) period = 0
        val selected = options[period].second

        // Period picker
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options.map { it.first })
            setSelection(period, false)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position != period) { period = position; render() }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        content.addView(hbox().apply {
            addView(label("Showing", 14f, Palette.muted))
            addView(spinner, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })

        // Totals
        val (out, inn) = d.totals(selected)
        content.addView(hbox().apply {
            addView(stat("Money in", Money.format(inn, decimals = false), Palette.credit), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stat("Money out", Money.format(out, decimals = false), Palette.debit).also { it.margins(this@MainActivity, l = 8, r = 8) }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
            addView(stat("Net", Money.format(inn - out, decimals = false), if (inn >= out) Palette.credit else Palette.debit), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, lp().apply { topMargin = dp(8) })

        // Monthly chart (always all months, so trends stay visible)
        val monthly = d.monthly()
        content.addView(card().apply {
            addView(label("Monthly money in and out", 16f, bold = true))
            addView(hbox().apply {
                addView(legendDot(Palette.credit)); addView(label("In  ", 12f, Palette.muted))
                addView(legendDot(Palette.debit)); addView(label("Out  · tap a month for details", 12f, Palette.muted))
            }, lp().apply { topMargin = dp(4); bottomMargin = dp(6) })
            val chart = MonthlyBarsView(this@MainActivity).apply {
                data = monthly
                onMonthTap = { i -> openTransactions(month = monthly[i].month) }
            }
            addView(HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false; addView(chart) })
        }, lp().apply { topMargin = dp(12) })

        // Category breakdowns
        content.addView(categoryCard("Where the money went", d.byCategory(Direction.DEBIT, selected), Direction.DEBIT, selected), lp().apply { topMargin = dp(12) })
        content.addView(categoryCard("Where the money came from", d.byCategory(Direction.CREDIT, selected), Direction.CREDIT, selected), lp().apply { topMargin = dp(12) })

        // Category x month table
        content.addView(matrixCard(d), lp().apply { topMargin = dp(12) })

        val statements = app.db.statements().size
        content.addView(label("${d.entries.size} transactions from $statements statement${if (statements == 1) "" else "s"}, ${d.months.first().format(monthFmt)} to ${d.months.last().format(monthFmt)}. Everything stays on this phone.", 12f, Palette.muted).apply {
            gravity = Gravity.CENTER
        }, lp().apply { topMargin = dp(16); bottomMargin = dp(24) })
    }

    private fun renderEmpty() {
        content.addView(card().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label("No statements yet", 20f, bold = true))
            addView(label("Import a bank statement PDF from any bank. It's read on this phone and never uploaded.", 14f, Palette.muted).apply {
                gravity = Gravity.CENTER
            }, lp().apply { topMargin = dp(8); bottomMargin = dp(12) })
            addView(button("Import a PDF statement") { pickPdf() })
            if (!ModelStore.isReady(this@MainActivity)) {
                addView(label("Optional: download the Qwen model in Settings so unusual layouts and merchants can be handled offline.", 12f, Palette.muted).apply {
                    gravity = Gravity.CENTER
                }, lp().apply { topMargin = dp(12) })
            }
        }, lp().apply { topMargin = dp(40) })
    }

    private fun stat(title: String, value: String, color: Int): View = card().apply {
        addView(label(title, 12f, Palette.muted))
        addView(label(value, 16f, color, bold = true).apply { maxLines = 1 })
    }

    private fun legendDot(color: Int): View = View(this).apply {
        background = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dpf(5f) }
        layoutParams = lp(dp(10), dp(10)).apply { rightMargin = dp(4) }
    }

    private fun categoryCard(title: String, totals: List<CategoryTotal>, dir: Direction, months: Set<YearMonth>?): View = card().apply {
        addView(label(title, 16f, bold = true))
        if (totals.isEmpty()) {
            addView(label("Nothing in this period.", 14f, Palette.muted)); return@apply
        }
        val sum = totals.sumOf { it.totalMinor }.coerceAtLeast(1)
        totals.forEachIndexed { i, t ->
            val color = if (dir == Direction.DEBIT) Palette.category[i % Palette.category.size] else Palette.credit
            val row = vbox().apply {
                setPadding(0, dp(10), 0, 0)
                addView(hbox().apply {
                    addView(label(t.category.label, 14f), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(label("${t.count} · ", 12f, Palette.muted))
                    addView(label(Money.format(t.totalMinor, decimals = false), 14f, bold = true))
                })
                addView(ShareBarView(this@MainActivity, t.totalMinor.toFloat() / sum, color), lp().apply { topMargin = dp(4) })
                setOnClickListener {
                    openTransactions(month = months?.singleOrNull(), category = t.category, direction = dir)
                }
            }
            addView(row)
        }
    }

    private fun matrixCard(d: Dashboard): View = card().apply {
        addView(hbox().apply {
            addView(label("Categories by month", 16f, bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(button(if (matrixDirection == Direction.DEBIT) "Showing: out" else "Showing: in") {
                matrixDirection = if (matrixDirection == Direction.DEBIT) Direction.CREDIT else Direction.DEBIT
                render()
            })
        })
        val months = d.months
        val (cats, grid) = d.matrix(matrixDirection, months)
        val table = TableLayout(this@MainActivity).apply { setPadding(0, dp(6), 0, 0) }
        fun cell(text: String, bold: Boolean = false, color: Int = Palette.text, alignEnd: Boolean = true) = TextView(this@MainActivity).apply {
            this.text = text; textSize = 12f; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = if (alignEnd) Gravity.END else Gravity.START
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        table.addView(TableRow(this@MainActivity).apply {
            addView(cell("Category", bold = true, alignEnd = false))
            months.forEach { addView(cell(it.format(shortFmt), bold = true, color = Palette.muted)) }
            addView(cell("Total", bold = true))
        })
        for (c in cats) {
            val row = TableRow(this@MainActivity).apply {
                addView(cell(c.label, alignEnd = false))
                var total = 0L
                months.forEach { m ->
                    val v = grid[c]?.get(m) ?: 0L
                    total += v
                    addView(cell(if (v == 0L) "–" else Money.compact(v), color = if (v == 0L) Palette.muted else Palette.text).apply {
                        setOnClickListener { openTransactions(month = m, category = c, direction = matrixDirection) }
                    })
                }
                addView(cell(Money.compact(total), bold = true))
            }
            table.addView(row)
        }
        table.addView(TableRow(this@MainActivity).apply {
            addView(cell("Total", bold = true, alignEnd = false))
            val monthly = d.monthly()
            months.forEachIndexed { i, _ ->
                val v = if (matrixDirection == Direction.DEBIT) monthly[i].debitMinor else monthly[i].creditMinor
                addView(cell(Money.compact(v), bold = true))
            }
            addView(cell(Money.compact(monthly.sumOf { if (matrixDirection == Direction.DEBIT) it.debitMinor else it.creditMinor }), bold = true))
        })
        addView(HorizontalScrollView(this@MainActivity).apply { addView(table) })
    }

    private fun openTransactions(month: YearMonth? = null, category: Category? = null, direction: Direction? = null) {
        startActivity(Intent(this, TransactionsActivity::class.java).apply {
            month?.let { putExtra(TransactionsActivity.EXTRA_MONTH, it.toString()) }
            category?.let { putExtra(TransactionsActivity.EXTRA_CATEGORY, it.name) }
            direction?.let { putExtra(TransactionsActivity.EXTRA_DIRECTION, it.name) }
        })
    }

    companion object {
        private const val REQ_PDF = 41
    }
}
