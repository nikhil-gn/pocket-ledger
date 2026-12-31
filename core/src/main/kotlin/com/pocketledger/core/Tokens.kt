package com.pocketledger.core

import java.time.LocalDate
import java.time.Month

/** Parses money tokens such as "1,23,456.78", "(500.00)", "250.00Cr", "-12.5", "₹1,000.00". */
object AmountParser {
    data class Amount(val minor: Long, val negative: Boolean, val marker: Direction?)

    private val core = Regex("""^[-+(]?(?:₹|rs\.?|inr)?[-+]?(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?\)?-?(cr|dr|c|d)?\.?$""", RegexOption.IGNORE_CASE)

    /**
     * Returns the parsed amount, or null when the token is not money.
     * Plain integers without commas or decimals (like reference numbers) are rejected.
     */
    fun parse(raw: String): Amount? {
        val t = raw.trim().replace(" ", "")
        if (t.isEmpty() || t.length > 24) return null
        val m = core.matchEntire(t) ?: return null
        val intPart = m.groupValues[1]
        val dec = m.groupValues[2]
        val hasComma = intPart.contains(',')
        if (!hasComma && dec.isEmpty()) return null
        if (!hasComma && intPart.length > 12) return null
        val whole = intPart.replace(",", "").toLongOrNull() ?: return null
        val frac = when (dec.length) { 0 -> 0L; 1 -> dec.toLong() * 10; else -> dec.toLong() }
        val negative = t.startsWith("-") || t.startsWith("(") || t.endsWith("-") ||
            t.contains("₹-") || Regex("""(?i)^(rs\.?|inr)-""").containsMatchIn(t)
        val marker = when (m.groupValues[3].lowercase()) {
            "cr", "c" -> Direction.CREDIT
            "dr", "d" -> Direction.DEBIT
            else -> null
        }
        return Amount(whole * 100 + frac, negative, marker)
    }

    fun isMarker(raw: String): Direction? = when (raw.trim().trimEnd('.').lowercase()) {
        "cr", "credit", "c" -> Direction.CREDIT
        "dr", "debit", "d" -> Direction.DEBIT
        else -> null
    }
}

/** Parses dates in the many formats banks use. Day-first unless told otherwise. */
class DateParser(private val dayFirst: Boolean = true) {

    data class Hit(val date: LocalDate, val tokens: Int)

    /** Tries to read a date from the start of [tokens]. Looks at up to three tokens ("01 Apr 2026"). */
    fun parseAt(tokens: List<String>, start: Int = 0): Hit? {
        if (start >= tokens.size) return null
        val t0 = clean(tokens[start])
        single(t0)?.let { return Hit(it, 1) }
        if (start + 2 < tokens.size) {
            val joined = t0 + " " + clean(tokens[start + 1]) + " " + clean(tokens[start + 2])
            single(joined)?.let { return Hit(it, 3) }
        }
        if (start + 1 < tokens.size) {
            val joined = t0 + " " + clean(tokens[start + 1])
            single(joined)?.let { return Hit(it, 2) }
        }
        return null
    }

    private fun clean(s: String) = s.trim().trimEnd(',', ';')

    private val numeric = Regex("""^(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{2}|\d{4})$""")
    private val iso = Regex("""^(\d{4})[/\-.](\d{1,2})[/\-.](\d{1,2})$""")
    private val dayMon = Regex("""^(\d{1,2})[\s\-/.]?([A-Za-z]{3,9})[\s\-/.,]*(\d{2}|\d{4})$""")
    private val monDay = Regex("""^([A-Za-z]{3,9})[\s\-/.]?(\d{1,2})[\s\-/.,]+(\d{2}|\d{4})$""")

    fun single(s: String): LocalDate? {
        numeric.matchEntire(s)?.let { m ->
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            val y = year(m.groupValues[3])
            return if (dayFirst) safe(y, b, a) else safe(y, a, b)
        }
        iso.matchEntire(s)?.let { m ->
            return safe(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }
        dayMon.matchEntire(s)?.let { m ->
            val mon = month(m.groupValues[2]) ?: return null
            return safe(year(m.groupValues[3]), mon, m.groupValues[1].toInt())
        }
        monDay.matchEntire(s)?.let { m ->
            val mon = month(m.groupValues[1]) ?: return null
            return safe(year(m.groupValues[3]), mon, m.groupValues[2].toInt())
        }
        return null
    }

    private fun year(s: String): Int {
        val v = s.toInt()
        return if (s.length == 2) (if (v > 70) 1900 + v else 2000 + v) else v
    }

    private fun safe(y: Int, m: Int, d: Int): LocalDate? =
        if (m !in 1..12 || d !in 1..31 || y !in 1990..2100) null
        else runCatching { LocalDate.of(y, m, d) }.getOrNull()

    companion object {
        private val months = mapOf(
            "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
            "jul" to 7, "aug" to 8, "sep" to 9, "sept" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
        )

        fun month(s: String): Int? {
            val l = s.lowercase()
            months[l]?.let { return it }
            if (l.length >= 3) Month.entries.forEach { if (it.name.lowercase().startsWith(l)) return it.value }
            return null
        }

        /**
         * Decides day-first vs month-first from all numeric dates seen at the start of lines.
         * A first number above 12 proves day-first; a second number above 12 proves month-first.
         */
        fun detectDayFirst(firstTokens: List<String>): Boolean {
            var dayFirstVotes = 0; var monthFirstVotes = 0
            val re = Regex("""^(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{2}|\d{4})$""")
            for (t in firstTokens) {
                val m = re.matchEntire(t.trim()) ?: continue
                val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
                if (a > 12 && b <= 12) dayFirstVotes++
                if (b > 12 && a <= 12) monthFirstVotes++
            }
            return monthFirstVotes <= dayFirstVotes
        }
    }
}
