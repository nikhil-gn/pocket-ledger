package com.pocketledger.core

import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatementParserTest {

    private fun dir(): File = File(javaClass.classLoader.getResource("statements")!!.toURI())

    private fun check(name: String) {
        val pdf = File(dir(), "$name.pdf")
        val exp = JSONObject(File(dir(), "$name.expected.json").readText())
        val result = StatementParser().parse(PdfWords.read(pdf))
        val txns = result.transactions
        val rows = exp.getJSONArray("rows")
        val mismatches = ArrayList<String>()
        for (i in 0 until minOf(rows.length(), txns.size)) {
            val r = rows.getJSONObject(i); val t = txns[i]
            val ok = t.date == LocalDate.parse(r.getString("date")) && t.amountMinor == r.getLong("amount") &&
                t.direction.name == r.getString("dir") && t.balanceMinor == r.getLong("balance")
            if (!ok) mismatches.add("#$i expected ${r.getString("date")} ${r.getLong("amount")} ${r.getString("dir")} ${r.getLong("balance")} got ${t.date} ${t.amountMinor} ${t.direction} ${t.balanceMinor} '${t.description}'")
        }
        println("$name: ${txns.size} txns, balance check ${result.balanceMatched}/${result.balanceComparable}, header=${result.headerFound}, warnings=${result.warnings}")
        txns.take(3).forEach { println("   ${it.date} ${it.direction} ${Money.format(it.amountMinor)} | ${it.description}") }
        assertEquals(exp.getInt("count"), txns.size, "count for $name; mismatches=$mismatches")
        assertTrue(mismatches.isEmpty(), "row mismatches in $name:\n" + mismatches.joinToString("\n"))
        assertEquals(exp.getLong("debit"), txns.filter { it.direction == Direction.DEBIT }.sumOf { it.amountMinor })
        assertEquals(exp.getLong("credit"), txns.filter { it.direction == Direction.CREDIT }.sumOf { it.amountMinor })
        assertEquals(exp.getLong("opening"), result.openingBalanceMinor, "opening balance for $name")
        assertTrue(result.looksReliable, "$name should look reliable")
    }

    /** Descriptions should hold the full wrapped narration, without dates, refs or amounts. */
    private fun checkDescriptions(name: String) {
        val exp = JSONObject(File(dir(), "$name.expected.json").readText())
        val txns = StatementParser().parse(PdfWords.read(File(dir(), "$name.pdf"))).transactions
        val rows = exp.getJSONArray("rows")
        var good = 0
        for (i in 0 until rows.length()) {
            val want = rows.getJSONObject(i).getString("desc").replace(" ", "")
            val got = txns[i].description.replace(" ", "")
            if (got == want) good++ else println("  desc #$i want '$want' got '$got'")
        }
        assertEquals(rows.length(), good, "descriptions matching in $name")
    }

    @Test fun hdfcLikeSevenColumnsWithWrappedNarration() { check("layout_a_hdfc_like"); checkDescriptions("layout_a_hdfc_like") }
    @Test fun newestFirstWithTextDates() { check("layout_b_newest_first"); checkDescriptions("layout_b_newest_first") }
    @Test fun singleAmountColumnWithDrCr() = check("layout_c_amount_drcr")
    @Test fun noHeaderUsesRunningBalance() = check("layout_d_no_header")
    @Test fun usMonthFirstDates() = check("layout_e_month_first")

    /** Bordered cells where the date and amounts sit on the last line of a wrapped narration. */
    @Test fun wrappedNarrationWithDateOnLastLine() { check("layout_f_wrapped_bottom"); checkDescriptions("layout_f_wrapped_bottom") }
}
