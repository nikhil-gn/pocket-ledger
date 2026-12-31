package com.pocketledger.app

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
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

/** Filterable transaction list. Tap a row to fix its category; the fix can be remembered for that merchant. */
class TransactionsActivity : Activity() {

    private val scope = MainScope()
    private var all: List<StoredTxn> = emptyList()
    private var shown: List<StoredTxn> = emptyList()

    private var month: YearMonth? = null
    private var category: Category? = null
    private var direction: Direction? = null
    private var query = ""

    private lateinit var monthSpinner: Spinner
    private lateinit var categorySpinner: Spinner
    private lateinit var directionSpinner: Spinner
    private lateinit var summary: TextView
    private val adapter = TxnAdapter()
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
    private val monthFmt = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        month = intent.getStringExtra(EXTRA_MONTH)?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        category = intent.getStringExtra(EXTRA_CATEGORY)?.let { runCatching { Category.valueOf(it) }.getOrNull() }
        direction = intent.getStringExtra(EXTRA_DIRECTION)?.let { runCatching { Direction.valueOf(it) }.getOrNull() }

        val root = vbox(10).apply { setBackgroundColor(Palette.bg) }
        monthSpinner = Spinner(this); categorySpinner = Spinner(this); directionSpinner = Spinner(this)
        root.addView(hbox().apply {
            addView(monthSpinner, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(directionSpinner, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        root.addView(categorySpinner)
        root.addView(EditText(this).apply {
            hint = "Search narration"
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; applyFilters() }
            })
        })
        summary = label("", 13f, Palette.muted)
        root.addView(summary, lp().apply { topMargin = dp(4); bottomMargin = dp(4) })
        val list = ListView(this).apply {
            this.adapter = this@TransactionsActivity.adapter
            divider = null
            setOnItemClickListener { _, _, position, _ -> editCategory(shown[position]) }
        }
        root.addView(list, lp(h = 0, weight = 1f))
        setContentView(root)
        load()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun load() {
        scope.launch {
            all = withContext(Dispatchers.IO) { app.db.all() }.sortedByDescending { it.txn.date }
            setupSpinners()
            applyFilters()
        }
    }

    private fun <T> Spinner.bind(options: List<Pair<String, T?>>, selected: T?, onPick: (T?) -> Unit) {
        adapter = ArrayAdapter(this@TransactionsActivity, android.R.layout.simple_spinner_dropdown_item, options.map { it.first })
        setSelection(options.indexOfFirst { it.second == selected }.coerceAtLeast(0), false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { onPick(options[position].second); applyFilters() }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun setupSpinners() {
        val months = all.map { YearMonth.from(it.txn.date) }.distinct().sortedDescending()
        monthSpinner.bind(listOf<Pair<String, YearMonth?>>("All months" to null) + months.map { it.format(monthFmt) to it }, month) { month = it }
        directionSpinner.bind(listOf("In and out" to null, "Money out" to Direction.DEBIT, "Money in" to Direction.CREDIT), direction) { direction = it }
        categorySpinner.bind(listOf<Pair<String, Category?>>("All categories" to null) + Category.entries.map { it.label to it }, category) { category = it }
    }

    private fun applyFilters() {
        val q = query.lowercase()
        shown = all.filter { s ->
            (month == null || YearMonth.from(s.txn.date) == month) &&
                (category == null || s.category == category) &&
                (direction == null || s.txn.direction == direction) &&
                (q.isEmpty() || s.txn.description.lowercase().contains(q))
        }
        val out = shown.filter { it.txn.direction == Direction.DEBIT }.sumOf { it.txn.amountMinor }
        val inn = shown.filter { it.txn.direction == Direction.CREDIT }.sumOf { it.txn.amountMinor }
        summary.text = "${shown.size} transactions · in ${Money.format(inn)} · out ${Money.format(out)}"
        adapter.notifyDataSetChanged()
    }

    private fun editCategory(s: StoredTxn) {
        val options = Category.entries.filter { it.allowedFor(s.txn.direction) }
        AlertDialog.Builder(this)
            .setTitle(s.txn.description.take(60))
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(s.category)) { dlg, which ->
                dlg.dismiss()
                val picked = options[which]
                if (picked != s.category) confirmLearn(s, picked)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Offers to remember the correction for this merchant, which also fixes earlier rows and future imports. */
    private fun confirmLearn(s: StoredTxn, picked: Category) {
        scope.launch {
            val similar = withContext(Dispatchers.IO) { app.db.similarCount(s.merchant, s.id) }
            val msg = "Remember \"${s.merchant}\" as ${picked.label}? Future statements will use this" +
                (if (similar > 0) ", and $similar earlier transaction${if (similar == 1) "" else "s"} from it will change too." else ".")
            AlertDialog.Builder(this@TransactionsActivity)
                .setTitle("Change to ${picked.label}")
                .setMessage(msg)
                .setPositiveButton("Remember") { _, _ -> save(s, picked, learn = true) }
                .setNegativeButton("Only this one") { _, _ -> save(s, picked, learn = false) }
                .show()
        }
    }

    private fun save(s: StoredTxn, picked: Category, learn: Boolean) {
        scope.launch {
            withContext(Dispatchers.IO) {
                if (learn) app.db.learn(s.merchant, picked)
                app.db.setCategory(s.id, picked, CategorySource.MANUAL)
            }
            load()
        }
    }

    private inner class TxnAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = shown[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val holder = (convertView?.tag as? Holder) ?: Holder()
            val s = shown[position]
            holder.desc.text = s.txn.description
            holder.meta.text = "${s.txn.date.format(dateFmt)} · ${s.category.label}" + when (s.source) {
                CategorySource.AI -> " · by Qwen"
                CategorySource.LEARNED -> " · your rule"
                CategorySource.MANUAL -> " · set by you"
                else -> ""
            }
            val debit = s.txn.direction == Direction.DEBIT
            holder.amount.text = (if (debit) "−" else "+") + Money.format(s.txn.amountMinor)
            holder.amount.setTextColor(if (debit) Palette.debit else Palette.credit)
            return holder.root
        }

        private inner class Holder {
            val desc = label("", 14f).apply { maxLines = 2 }
            val meta = label("", 12f, Palette.muted)
            val amount = label("", 14f, bold = true)
            val root: LinearLayout = card().apply {
                orientation = LinearLayout.HORIZONTAL
                addView(vbox().apply { addView(desc); addView(meta) }, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(amount, lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
                layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                tag = this@Holder
            }
        }
    }

    companion object {
        const val EXTRA_MONTH = "month"
        const val EXTRA_CATEGORY = "category"
        const val EXTRA_DIRECTION = "direction"
    }
}
