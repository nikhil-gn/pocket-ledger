package com.pocketledger.core

import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MoreParserTest {

    private fun w(t: String, x: Float, y: Float) = Word(t, x, y, t.length * 4f, 6f, 0)

    /** Single signed "Amount" column (minus = money out), as some neobanks and card statements use. */
    @Test fun signedSingleAmountColumn() {
        val words = listOf(
            w("Date", 40f, 100f), w("Description", 120f, 100f), w("Amount", 400f, 100f), w("Balance", 480f, 100f),
            w("2026-06-01", 40f, 120f), w("UPI", 120f, 120f), w("SWIGGY", 140f, 120f), w("-450.00", 400f, 120f), w("9,550.00", 480f, 120f),
            w("2026-06-02", 40f, 135f), w("SALARY", 120f, 135f), w("ACME", 150f, 135f), w("50,000.00", 400f, 135f), w("59,550.00", 480f, 135f),
            w("2026-06-03", 40f, 150f), w("ATM", 120f, 150f), w("WDL", 140f, 150f), w("-2,000.00", 400f, 150f), w("57,550.00", 480f, 150f),
        )
        val r = StatementParser().parse(words)
        assertEquals(3, r.transactions.size)
        assertEquals(listOf(Direction.DEBIT, Direction.CREDIT, Direction.DEBIT), r.transactions.map { it.direction })
        assertEquals(1_000_000L, r.openingBalanceMinor)
        assertEquals("SALARY ACME", r.transactions[1].description)
    }

    /** Built-in rules should label most of a typical statement before the AI is even asked. */
    @Test fun rulesCoverMostOfAStatement() {
        val dir = File(javaClass.classLoader.getResource("statements")!!.toURI())
        val txns = StatementParser().parse(PdfWords.read(File(dir, "layout_a_hdfc_like.pdf"))).transactions
        val rows = JSONObject(File(dir, "layout_a_hdfc_like.expected.json").readText()).getJSONArray("rows")
        val c = Categorizer()
        var same = 0
        txns.forEachIndexed { i, t ->
            val want = rows.getJSONObject(i).getString("cat")
            val got = c.categorize(t).category.name
            if (want == got) same++ else println("  cat #$i want $want got $got | ${t.description}")
        }
        println("rules matched $same/${txns.size}")
        assertTrue(same >= txns.size * 0.9, "rules matched only $same of ${txns.size}")
    }
}
