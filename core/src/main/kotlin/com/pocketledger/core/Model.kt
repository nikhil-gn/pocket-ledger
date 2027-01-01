package com.pocketledger.core

import java.time.LocalDate

/** One word on a statement page, with its position in PDF points (y grows downward). */
data class Word(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float = 8f,
    val page: Int = 0,
) {
    val right: Float get() = x + width
    val cx: Float get() = x + width / 2f
}

/** A single glyph as reported by a PDF text extractor. Used to rebuild words. */
data class Glyph(
    val text: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val spaceWidth: Float,
    val page: Int,
)

enum class Direction { DEBIT, CREDIT }

/** A parsed transaction. Money is kept in minor units (paise / cents) to avoid rounding errors. */
data class Transaction(
    val date: LocalDate,
    val description: String,
    val amountMinor: Long,
    val direction: Direction,
    val balanceMinor: Long? = null,
) {
    val signedMinor: Long get() = if (direction == Direction.DEBIT) -amountMinor else amountMinor

    /** Key used to skip the same transaction when overlapping statements are imported. */
    fun dedupKey(): String {
        val norm = description.lowercase().replace(Regex("[^a-z0-9]"), "")
        return "${date}|$direction|$amountMinor|${balanceMinor ?: ""}|${norm.take(40)}"
    }
}

data class ParseResult(
    val transactions: List<Transaction>,
    val openingBalanceMinor: Long?,
    /** Rows where the previous balance and this row's balance could both be compared. */
    val balanceComparable: Int,
    /** Of those, how many agreed exactly with debit/credit amounts. */
    val balanceMatched: Int,
    val headerFound: Boolean,
    val warnings: List<String> = emptyList(),
) {
    /** True when the result looks trustworthy enough to save without the AI fallback. */
    val looksReliable: Boolean
        get() {
            if (transactions.isEmpty()) return false
            if (balanceComparable < 3) return headerFound
            return balanceMatched.toDouble() / balanceComparable >= 0.8
        }

    val fromDate: LocalDate? get() = transactions.minOfOrNull { it.date }
    val toDate: LocalDate? get() = transactions.maxOfOrNull { it.date }
}

object Money {
    /** Formats minor units as Indian-style grouped rupees, e.g. 12345678 -> "1,23,456.78". */
    fun format(minor: Long, symbol: String = "₹", decimals: Boolean = true): String {
        val neg = minor < 0
        // Whole rupees are rounded, not cut off.
        val abs = kotlin.math.abs(minor).let { if (decimals) it else (it + 50) / 100 * 100 }
        val whole = abs / 100
        val frac = abs % 100
        val s = whole.toString()
        val grouped = if (s.length <= 3) s else {
            val last3 = s.takeLast(3)
            var rest = s.dropLast(3)
            val parts = ArrayList<String>()
            while (rest.length > 2) { parts.add(0, rest.takeLast(2)); rest = rest.dropLast(2) }
            if (rest.isNotEmpty()) parts.add(0, rest)
            parts.joinToString(",") + "," + last3
        }
        val body = if (decimals) "$grouped.${frac.toString().padStart(2, '0')}" else grouped
        return (if (neg) "-" else "") + symbol + body
    }

    /** Short form for chart labels: 1.2L, 45.3K, 2.1Cr. */
    fun compact(minor: Long): String {
        val r = kotlin.math.abs(minor) / 100.0
        val sign = if (minor < 0) "-" else ""
        return sign + when {
            r >= 1_00_00_000 -> String.format("%.1fCr", r / 1_00_00_000)
            r >= 1_00_000 -> String.format("%.1fL", r / 1_00_000)
            r >= 1_000 -> String.format("%.1fK", r / 1_000)
            else -> String.format("%.0f", r)
        }
    }
}
