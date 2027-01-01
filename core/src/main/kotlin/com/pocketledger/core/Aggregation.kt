package com.pocketledger.core

import java.time.YearMonth

data class LedgerEntry(val txn: Transaction, val category: Category)

data class MonthTotals(val month: YearMonth, val debitMinor: Long, val creditMinor: Long) {
    val netMinor: Long get() = creditMinor - debitMinor
}

data class CategoryTotal(val category: Category, val totalMinor: Long, val count: Int)

/** All the "cuts" the dashboard shows, computed from stored entries. */
class Dashboard(entries: List<LedgerEntry>) {
    val entries: List<LedgerEntry> = entries.sortedBy { it.txn.date }

    val months: List<YearMonth> = this.entries.map { YearMonth.from(it.txn.date) }.distinct().sorted()

    fun monthly(): List<MonthTotals> = months.map { m ->
        val inMonth = entries.filter { YearMonth.from(it.txn.date) == m }
        MonthTotals(
            m,
            inMonth.filter { it.txn.direction == Direction.DEBIT }.sumOf { it.txn.amountMinor },
            inMonth.filter { it.txn.direction == Direction.CREDIT }.sumOf { it.txn.amountMinor },
        )
    }

    fun byCategory(direction: Direction, months: Set<YearMonth>? = null): List<CategoryTotal> =
        entries.asSequence()
            .filter { it.txn.direction == direction && (months == null || YearMonth.from(it.txn.date) in months) }
            .groupBy { it.category }
            .map { (c, list) -> CategoryTotal(c, list.sumOf { it.txn.amountMinor }, list.size) }
            .sortedByDescending { it.totalMinor }

    /** Month x category totals for one direction: rows are categories (largest first), columns are months. */
    fun matrix(direction: Direction, monthsIn: List<YearMonth> = months): Pair<List<Category>, Map<Category, Map<YearMonth, Long>>> {
        val set = monthsIn.toSet()
        val cats = byCategory(direction, set).map { it.category }
        val grid = cats.associateWith { c ->
            monthsIn.associateWith { m ->
                entries.filter { it.category == c && it.txn.direction == direction && YearMonth.from(it.txn.date) == m }
                    .sumOf { it.txn.amountMinor }
            }
        }
        return cats to grid
    }

    fun totals(monthsIn: Set<YearMonth>? = null): Pair<Long, Long> {
        val f = entries.filter { monthsIn == null || YearMonth.from(it.txn.date) in monthsIn }
        return f.filter { it.txn.direction == Direction.DEBIT }.sumOf { it.txn.amountMinor } to
            f.filter { it.txn.direction == Direction.CREDIT }.sumOf { it.txn.amountMinor }
    }
}


data class TypeTotal(val type: TxnType, val totalMinor: Long, val count: Int)

/** Two-tier views over one period: Money in / Money out, then their types, then categories. */
class PeriodView(all: List<LedgerEntry>, val period: Period) {
    val entries: List<LedgerEntry> = all.filter { period.contains(it.txn.date) }
    private val allMonths = all.map { YearMonth.from(it.txn.date) }.distinct().sorted()

    fun total(d: Direction): Long = entries.filter { it.txn.direction == d }.sumOf { it.txn.amountMinor }

    fun total(t: TxnType): Long = entries.filter { typeOf(it) == t }.sumOf { it.txn.amountMinor }

    fun byType(d: Direction): List<TypeTotal> = TxnType.forDirection(d).map { t ->
        val list = entries.filter { typeOf(it) == t }
        TypeTotal(t, list.sumOf { it.txn.amountMinor }, list.size)
    }

    fun byCategory(t: TxnType): List<CategoryTotal> = entries.filter { typeOf(it) == t }
        .groupBy { it.category }
        .map { (c, l) -> CategoryTotal(c, l.sumOf { it.txn.amountMinor }, l.size) }
        .sortedByDescending { it.totalMinor }

    /** Spend per month across the period (for ALL, every month with data). */
    fun monthlySpend(): List<Pair<YearMonth, Long>> = period.months(allMonths).map { m ->
        m to entries.filter { YearMonth.from(it.txn.date) == m && typeOf(it) == TxnType.SPEND }.sumOf { it.txn.amountMinor }
    }

    companion object {
        fun typeOf(e: LedgerEntry) = TxnType.of(e.category, e.txn.direction)
    }
}
