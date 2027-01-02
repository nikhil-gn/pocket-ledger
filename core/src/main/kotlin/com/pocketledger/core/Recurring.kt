package com.pocketledger.core

import java.time.LocalDate
import java.time.YearMonth

/** A payment that goes out about once a month for about the same amount. */
data class RecurringPayment(
    val payee: String,
    val category: Category,
    val typicalMinor: Long,
    val months: Int,
    val lastDate: LocalDate,
    /** When the next one is likely, going by the usual day of the month. */
    val nextDate: LocalDate,
) {
    /** Spend (bills, rent, EMIs, subscriptions) or money moved: transfers out and investments. */
    val type: TxnType get() = TxnType.of(category, Direction.DEBIT)
}

object RecurringDetector {

    /**
     * Finds monthly payments: the same payee in at least [minMonths] months, at most two payments a month,
     * mostly within 20% of the usual amount, with few gaps, and still going (seen in the last 45 days of data).
     */
    fun find(entries: List<LedgerEntry>, minMonths: Int = 3): List<RecurringPayment> {
        val debits = entries.filter { it.txn.direction == Direction.DEBIT && it.category != Category.CASH && it.category != Category.FEES && it.category != Category.REVERSED }
        if (debits.isEmpty()) return emptyList()
        val latest = entries.maxOf { it.txn.date }
        val out = ArrayList<RecurringPayment>()
        for ((key, group) in debits.groupBy { MerchantKey.of(it.txn.description) }) {
            if (key.isBlank()) continue
            val byMonth = group.groupBy { YearMonth.from(it.txn.date) }
            if (byMonth.size < minMonths || byMonth.values.any { it.size > 2 }) continue
            val amounts = group.map { it.txn.amountMinor }.sorted()
            val median = amounts[amounts.size / 2]
            val close = amounts.count { kotlin.math.abs(it - median) <= median / 5 }
            if (close * 10 < amounts.size * 7) continue
            val months = byMonth.keys.sorted()
            val span = months.first().until(months.last(), java.time.temporal.ChronoUnit.MONTHS) + 1
            if (span > months.size * 3 / 2 + 1) continue
            val last = group.maxOf { it.txn.date }
            if (last.isBefore(latest.minusDays(45))) continue
            val days = group.map { it.txn.date.dayOfMonth }.sorted()
            val usualDay = days[days.size / 2]
            val nextMonth = YearMonth.from(last).plusMonths(1)
            val next = nextMonth.atDay(minOf(usualDay, nextMonth.lengthOfMonth()))
            val cat = group.groupingBy { it.category }.eachCount().maxByOrNull { it.value }!!.key
            out += RecurringPayment(PayeeParser.parse(group.last().txn.description).name, cat, median, months.size, last, next)
        }
        return out.sortedByDescending { it.typicalMinor }
    }
}
