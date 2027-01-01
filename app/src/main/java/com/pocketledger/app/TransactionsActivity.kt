package com.pocketledger.app

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Direction
import com.pocketledger.core.Granularity
import com.pocketledger.core.Money
import com.pocketledger.core.PayeeParser
import com.pocketledger.core.Period
import com.pocketledger.core.TxnType
import com.pocketledger.core.needsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Activity: a diary of payments, filterable on either tier (In/Out, then type, then category) and groupable. */
class TransactionsActivity : BaseActivity() {

    enum class Group(val label: String) { DAY("Day"), TYPE("Type"), CATEGORY("Category"), PAYEE("Payee") }

    private sealed class Item {
        data class Header(val title: String, val total: String) : Item()
        data class Row(val s: StoredTxn, val payee: String, val method: String) : Item()
    }

    private var all: List<StoredTxn> = emptyList()
    private var items: List<Item> = emptyList()

    private var period: Period = Period.ALL
    private var direction: Direction? = null
    private var type: TxnType? = null
    private var category: Category? = null
    private var unsortedOnly = false
    private var group = Group.DAY
    private var query = ""
    private var searching = false

    private lateinit var filters: LinearLayout
    private lateinit var summary: TextView
    private lateinit var search: EditText
    private val adapter = Adapter()
    private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Palette.bg
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        readExtras(intent)
        val root = vbox().apply { setBackgroundColor(Palette.bg) }
        root.addView(topBar("Activity", "⌕" to { toggleSearch() }, "+" to { pickPdf() }))
        search = EditText(this).apply {
            hint = "Search payees, categories or amounts"
            setSingleLine(); textSize = 16f
            background = rounded(android.graphics.Color.WHITE, 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            visibility = View.GONE
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; apply() }
            })
        }
        root.addView(search, lp().apply { leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(6) })
        filters = vbox().apply { setPadding(dp(16), 0, dp(16), dp(4)) }
        root.addView(filters)
        summary = label("", 13.5f, Palette.muted).apply { setPadding(dp(20), dp(2), dp(20), dp(2)) }
        root.addView(summary)
        val list = ListView(this).apply {
            adapter = this@TransactionsActivity.adapter
            divider = null
            setPadding(dp(16), 0, dp(16), dp(12)); clipToPadding = false
            setOnItemClickListener { _, _, pos, _ -> (items[pos] as? Item.Row)?.let { editCategory(it) } }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, state: Int) { if (state != 0) hideKeyboard() }
                override fun onScroll(v: AbsListView?, a: Int, b: Int, c: Int) = Unit
            })
        }
        root.addView(list, lp(h = 0, weight = 1f))
        root.addView(bottomNav(Tab.ACTIVITY))
        setContentView(root)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasExtra(EXTRA_GRAN)) { readExtras(intent); renderFilters(); apply() }
    }

    // Always reload: this screen is brought back (not recreated) after statements are added elsewhere.
    override fun onResume() { super.onResume(); reload() }

    private fun readExtras(i: Intent) {
        if (!i.hasExtra(EXTRA_GRAN)) { period = app.period ?: Period.ALL; return }
        val g = runCatching { Granularity.valueOf(i.getStringExtra(EXTRA_GRAN)!!) }.getOrDefault(Granularity.ALL)
        val start = i.getStringExtra(EXTRA_START)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        period = if (g == Granularity.ALL || start == null) Period.ALL else Period.of(g, start)
        direction = i.getStringExtra(EXTRA_DIRECTION)?.let { runCatching { Direction.valueOf(it) }.getOrNull() }
        type = i.getStringExtra(EXTRA_TYPE)?.let { runCatching { TxnType.valueOf(it) }.getOrNull() }
        category = i.getStringExtra(EXTRA_CATEGORY)?.let { runCatching { Category.valueOf(it) }.getOrNull() }
        unsortedOnly = i.getBooleanExtra(EXTRA_UNSORTED, false)
        i.removeExtra(EXTRA_GRAN)
    }

    override fun reload() {
        scope.launch {
            all = withContext(Dispatchers.IO) { app.db.all() }.sortedWith(compareByDescending<StoredTxn> { it.txn.date }.thenByDescending { it.id })
            renderFilters(); apply()
        }
    }

    // ------------------------------------------------------------ filters

    private fun renderFilters() {
        filters.removeAllViews()
        val dirs = listOf<Direction?>(null, Direction.CREDIT, Direction.DEBIT)
        filters.addView(segmented(listOf("All", "Money in", "Money out"), dirs.indexOf(direction)) { i ->
            direction = dirs[i]
            if (type != null && direction != null && type!!.direction != direction) type = null
            if (category != null && direction != null && !category!!.allowedFor(direction!!)) category = null
            hideKeyboard(); renderFilters(); apply()
        })
        val chips = ArrayList<View>()
        chips += chip(if (period.granularity == Granularity.ALL) "All time ▾" else period.label + " ▾", period.granularity != Granularity.ALL) { pickPeriod() }
        chips += chip(type?.let { "${it.label} ×" } ?: "Type ▾", type != null) { if (type != null) { type = null; renderFilters(); apply() } else pickType() }
        chips += chip(category?.let { "${it.label} ×" } ?: "Category ▾", category != null) { if (category != null) { category = null; renderFilters(); apply() } else pickCategory() }
        chips += chip("Group: ${group.label.lowercase()} ▾", false) { pickGroup() }
        if (unsortedOnly) chips += chip("Needs a category ×", true) { unsortedOnly = false; renderFilters(); apply() }
        filters.addView(chipRow(chips), lp().apply { topMargin = dp(10); bottomMargin = dp(4) })
    }

    private fun choose(title: String, options: List<String>, onPick: (Int) -> Unit) {
        hideKeyboard()
        AlertDialog.Builder(this).setTitle(title).setItems(options.toTypedArray()) { _, i -> onPick(i) }.show()
    }

    private fun pickPeriod() {
        val months = all.map { YearMonth.from(it.txn.date) }.distinct().sortedDescending()
        val opts = ArrayList<Period>()
        opts += Period.ALL
        months.map { Period.of(Granularity.YEAR, it.atDay(1)) }.distinct().forEach { opts += it }
        months.map { Period.of(Granularity.QUARTER, it.atDay(1)) }.distinct().forEach { opts += it }
        months.forEach { opts += Period.of(Granularity.MONTH, it.atDay(1)) }
        choose("Show", opts.map { if (it.granularity == Granularity.ALL) "All time" else "${it.granularity.label}: ${it.label}" }) { i ->
            period = opts[i]; renderFilters(); apply()
        }
    }

    private fun pickType() {
        val opts = if (direction == null) TxnType.entries else TxnType.forDirection(direction!!)
        choose("Type", opts.map { (if (it.direction == Direction.CREDIT) "In · " else "Out · ") + it.label }) { i ->
            type = opts[i]; direction = type!!.direction; renderFilters(); apply()
        }
    }

    private fun pickCategory() {
        // Categories actually used under the current filters come first.
        val used = filtered(ignoreCategory = true).groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val rest = Category.entries.filter { it !in used && (direction == null || it.allowedFor(direction!!)) }
        val opts = used + rest
        choose("Category", opts.map { c -> c.label + (if (c in used) "" else "  (none yet)") }) { i ->
            category = opts[i]; renderFilters(); apply()
        }
    }

    private fun pickGroup() = choose("Group by", Group.entries.map { it.label }) { i -> group = Group.entries[i]; renderFilters(); apply() }

    private fun toggleSearch() {
        searching = !searching
        search.visibility = if (searching) View.VISIBLE else View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (searching) { search.requestFocus(); imm.showSoftInput(search, 0) } else { search.setText(""); hideKeyboard() }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
    }

    // ------------------------------------------------------------ list

    private fun typeOf(s: StoredTxn) = TxnType.of(s.category, s.txn.direction)

    private fun filtered(ignoreCategory: Boolean = false): List<StoredTxn> {
        val q = query.lowercase()
        val qDigits = q.filter { it.isDigit() }
        return all.filter { s ->
            period.contains(s.txn.date) &&
                (direction == null || s.txn.direction == direction) &&
                (type == null || typeOf(s) == type) &&
                (ignoreCategory || category == null || s.category == category) &&
                (!unsortedOnly || needsCategory(s.category, s.source)) &&
                (q.isEmpty() || s.txn.description.lowercase().contains(q) || s.category.label.lowercase().contains(q) ||
                    (qDigits.length >= 2 && (s.txn.amountMinor / 100).toString().contains(qDigits)))
        }
    }

    private fun apply() {
        val list = filtered()
        val rows = list.map { s -> val p = PayeeParser.parse(s.txn.description); Item.Row(s, p.name, p.method) }
        val out = ArrayList<Item>()
        fun header(title: String, group: List<Item.Row>) {
            val o = group.filter { it.s.txn.direction == Direction.DEBIT }.sumOf { it.s.txn.amountMinor }
            val i = group.filter { it.s.txn.direction == Direction.CREDIT }.sumOf { it.s.txn.amountMinor }
            val t = listOfNotNull(if (o > 0) "${fmtMoney(o)} out" else null, if (i > 0) "${fmtMoney(i)} in" else null).joinToString(" · ")
            out += Item.Header(title, t)
        }
        when (group) {
            Group.DAY -> rows.groupBy { it.s.txn.date }.forEach { (d, g) -> header(d.format(dayFmt), g); out += g }
            Group.TYPE -> rows.groupBy { typeOf(it.s) }.toSortedMap().forEach { (t, g) -> header((if (t.direction == Direction.CREDIT) "In · " else "Out · ") + t.label, g); out += g }
            Group.CATEGORY -> rows.groupBy { it.s.category }.entries.sortedByDescending { e -> e.value.sumOf { it.s.txn.amountMinor } }
                .forEach { (c, g) -> header(c.label, g); out += g }
            Group.PAYEE -> rows.groupBy { it.payee }.entries.sortedByDescending { e -> e.value.sumOf { it.s.txn.amountMinor } }
                .forEach { (p, g) -> header("$p · ${g.size}", g); out += g }
        }
        items = out
        val active = period.granularity != Granularity.ALL || direction != null || type != null || category != null || unsortedOnly || query.isNotEmpty()
        val o = list.filter { it.txn.direction == Direction.DEBIT }.sumOf { it.txn.amountMinor }
        val i = list.filter { it.txn.direction == Direction.CREDIT }.sumOf { it.txn.amountMinor }
        summary.text = if (list.isEmpty()) "Nothing matches these filters." else if (active)
            "${list.size} payment${if (list.size == 1) "" else "s"}" + (if (o > 0) " · ${fmtMoney(o)} out" else "") + (if (i > 0) " · ${fmtMoney(i)} in" else "")
        else ""
        summary.visibility = if (summary.text.isEmpty()) View.GONE else View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    // ------------------------------------------------------------ fixing a category

    private fun editCategory(r: Item.Row) {
        hideKeyboard()
        val s = r.s
        val options = Category.entries.filter { it.allowedFor(s.txn.direction) }
        val full = Money.format(s.txn.amountMinor)
        AlertDialog.Builder(this)
            .setTitle("${r.payee} · $full")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(s.category)) { dlg, which ->
                dlg.dismiss()
                val picked = options[which]
                if (picked != s.category) confirmLearn(r, picked)
            }
            .setNeutralButton("Bank details") { _, _ ->
                AlertDialog.Builder(this).setTitle("From your statement")
                    .setMessage("${s.txn.date.format(dayFmt)}\n$full\n\n${s.txn.description}")
                    .setPositiveButton("OK", null).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmLearn(r: Item.Row, picked: Category) {
        val s = r.s
        scope.launch {
            val similar = withContext(Dispatchers.IO) { app.db.similarCount(s.merchant, s.id) }
            if (similar == 0) { save(s, picked, learn = true, similar = 0, payee = r.payee); return@launch }
            AlertDialog.Builder(this@TransactionsActivity)
                .setTitle("Always use ${picked.label} for ${r.payee}?")
                .setMessage("$similar other payment${if (similar == 1) "" else "s"} to ${r.payee} will change too, and future statements will follow.")
                .setPositiveButton("Always") { _, _ -> save(s, picked, true, similar, r.payee) }
                .setNegativeButton("Just this one") { _, _ -> save(s, picked, false, 0, r.payee) }
                .show()
        }
    }

    private fun save(s: StoredTxn, picked: Category, learn: Boolean, similar: Int, payee: String) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (learn) app.db.learn(s.merchant, picked)
                app.db.setCategory(s.id, picked, CategorySource.MANUAL)
            }
            android.widget.Toast.makeText(this@TransactionsActivity,
                if (learn && similar > 0) "${picked.label}. $similar other $payee payment${if (similar == 1) "" else "s"} updated." else picked.label,
                android.widget.Toast.LENGTH_SHORT).show()
            reload()
        }
    }

    // ------------------------------------------------------------ adapter

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (items[position] is Item.Header) 0 else 1
        override fun isEnabled(position: Int) = items[position] is Item.Row

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = when (val it = items[position]) {
            is Item.Header -> ((convertView as? LinearLayout) ?: hbox().apply {
                setPadding(dp(4), dp(16), dp(4), dp(6))
                addView(label("", 13.5f, Palette.muted, bold = true), lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(label("", 13.5f, Palette.muted))
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }).also { v -> (v.getChildAt(0) as TextView).text = it.title; (v.getChildAt(1) as TextView).text = it.total }
            is Item.Row -> {
                val v = (convertView as? LinearLayout) ?: hbox().apply {
                    background = rounded(android.graphics.Color.WHITE, 14f)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    addView(avatar("", Palette.soft))
                    addView(vbox().apply {
                        setPadding(dp(12), 0, dp(8), 0)
                        addView(label("", 15f, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                        addView(label("", 13f, Palette.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(label("", 15f, bold = true).apply { gravity = Gravity.END })
                    layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val s = it.s
                val av = v.getChildAt(0) as TextView
                av.text = it.payee.firstOrNull { c -> c.isLetterOrDigit() }?.uppercase() ?: "•"
                av.background = rounded(Palette.forCategory(s.category), 12f)
                val texts = v.getChildAt(1) as LinearLayout
                (texts.getChildAt(0) as TextView).text = it.payee
                val src = when (s.source) { CategorySource.AI -> " · smart sorting"; CategorySource.LEARNED -> " · your rule"; CategorySource.MANUAL -> " · set by you"; else -> "" }
                (texts.getChildAt(1) as TextView).text = "${it.method} · ${s.category.label}$src"
                val amt = v.getChildAt(2) as TextView
                val credit = s.txn.direction == Direction.CREDIT
                amt.text = (if (credit) "+" else "") + fmtMoney(s.txn.amountMinor)
                amt.setTextColor(if (credit) Palette.inkGreen else Palette.text)
                v
            }
        }
    }

    companion object {
        const val EXTRA_GRAN = "gran"
        const val EXTRA_START = "start"
        const val EXTRA_DIRECTION = "direction"
        const val EXTRA_TYPE = "type"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_UNSORTED = "unsorted"
    }
}
