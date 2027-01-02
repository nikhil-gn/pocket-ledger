package com.pocketledger.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The second tier under Money in and Money out. Categories sit under these. */
enum class TxnType(val label: String, val direction: Direction) {
    EARNINGS("Earnings", Direction.CREDIT),
    REFUNDS("Refunds", Direction.CREDIT),
    TRANSFER_IN("Transfers in", Direction.CREDIT),
    SPEND("Spend", Direction.DEBIT),
    INVESTMENTS("Investments", Direction.DEBIT),
    TRANSFER_OUT("Transfers out", Direction.DEBIT);

    companion object {
        fun of(category: Category, direction: Direction): TxnType =
            if (direction == Direction.CREDIT) when (category) {
                Category.REFUND -> REFUNDS
                Category.TRANSFERS, Category.OWN_TRANSFER, Category.INVESTMENTS, Category.REVERSED -> TRANSFER_IN
                else -> EARNINGS
            } else when (category) {
                Category.INVESTMENTS -> INVESTMENTS
                Category.TRANSFERS, Category.OWN_TRANSFER, Category.REVERSED -> TRANSFER_OUT
                else -> SPEND
            }

        fun forDirection(d: Direction) = entries.filter { it.direction == d }
    }
}

enum class Granularity(val label: String) { MONTH("Month"), QUARTER("Quarter"), YEAR("Year"), ALL("All") }

/** A reporting period. [start] and [end] are inclusive; both null means all time. */
data class Period(val granularity: Granularity, val start: LocalDate?, val end: LocalDate?) {

    fun contains(d: LocalDate): Boolean = (start == null || !d.isBefore(start)) && (end == null || !d.isAfter(end))

    val label: String
        get() = when (granularity) {
            Granularity.ALL -> "All time"
            Granularity.MONTH -> start!!.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
            Granularity.QUARTER -> start!!.format(DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)) + " to " +
                end!!.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH))
            Granularity.YEAR -> start!!.year.toString()
        }

    fun shift(steps: Int): Period = when (granularity) {
        Granularity.ALL -> this
        Granularity.MONTH -> of(granularity, start!!.plusMonths(steps.toLong()))
        Granularity.QUARTER -> of(granularity, start!!.plusMonths(3L * steps))
        Granularity.YEAR -> of(granularity, start!!.plusYears(steps.toLong()))
    }

    /** Months inside this period (for ALL, the months that have data). */
    fun months(dataMonths: List<YearMonth>): List<YearMonth> =
        if (granularity == Granularity.ALL) dataMonths
        else generateSequence(YearMonth.from(start!!)) { it.plusMonths(1) }.takeWhile { !it.atDay(1).isAfter(end!!) }.toList()

    companion object {
        val ALL = Period(Granularity.ALL, null, null)

        fun of(g: Granularity, anyDay: LocalDate): Period = when (g) {
            Granularity.ALL -> ALL
            Granularity.MONTH -> YearMonth.from(anyDay).let { Period(g, it.atDay(1), it.atEndOfMonth()) }
            Granularity.QUARTER -> {
                val firstMonth = ((anyDay.monthValue - 1) / 3) * 3 + 1
                val s = LocalDate.of(anyDay.year, firstMonth, 1)
                Period(g, s, s.plusMonths(3).minusDays(1))
            }
            Granularity.YEAR -> Period(g, LocalDate.of(anyDay.year, 1, 1), LocalDate.of(anyDay.year, 12, 31))
        }
    }
}
