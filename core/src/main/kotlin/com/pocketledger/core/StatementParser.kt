package com.pocketledger.core

import java.time.LocalDate
import kotlin.math.abs

/**
 * Bank-agnostic statement parser working on positioned words.
 *
 * 1. Group words into lines; find the table header by its column words (date, narration, debit, credit, balance...).
 * 2. A line that starts with a date and carries money is a transaction. Lines without a date are wrapped
 *    narration. Some banks print the date on the narration's first line (text continues below); others on its
 *    last line (text starts above). Each run of such lines goes to the row above or below by the vertical gaps:
 *    lines of one table cell sit closer together than lines of neighbouring rows.
 * 3. Money is assigned to the nearest header column. Where columns are missing or ambiguous, the running
 *    balance decides debit vs credit (balance went down by the amount = debit).
 */
class StatementParser {

    enum class Col { DATE, VALUE_DATE, DESC, REF, DEBIT, CREDIT, AMOUNT, DRCR, BALANCE, OTHER }

    data class Column(val type: Col, val left: Float, val right: Float) {
        val cx: Float get() = (left + right) / 2f
    }

    private data class RawRow(
        val date: LocalDate,
        val desc: StringBuilder,
        var debit: Long? = null,
        var credit: Long? = null,
        var amount: Long? = null,
        var amountHint: Direction? = null,
        var balance: Long? = null,
        var lastY: Float,
        var page: Int,
        val dateY: Float = lastY,
        val datePage: Int = page,
    )

    /** A narration line with no date, waiting to be given to the row above or below it. */
    private class TextLine(val words: List<Word>, val y: Float, val page: Int, val cols: List<Column>, val orphan: Boolean = false)

    fun parse(words: List<Word>): ParseResult {
        val lines = Layout.lines(words)
        val warnings = ArrayList<String>()
        val dayFirst = DateParser.detectDayFirst(lines.mapNotNull { it.words.firstOrNull()?.text })
        val dates = DateParser(dayFirst)

        // Header per page; pages without one reuse the last header seen.
        val headerByPage = HashMap<Int, Pair<Int, List<Column>>>() // page -> (line index, columns)
        lines.forEachIndexed { i, line ->
            if (headerByPage.containsKey(line.page)) return@forEachIndexed
            val cols = detectHeader(line, lines.getOrNull(i + 1))
            if (cols != null) headerByPage[line.page] = i to cols
        }
        val headerFound = headerByPage.isNotEmpty()
        if (!headerFound) warnings.add("No table header found; columns were inferred from the running balance.")

        var opening: Long? = null
        val rows = ArrayList<RawRow>()
        val seq = ArrayList<Any>() // RawRow and TextLine in reading order
        var current: RawRow? = null
        var columns: List<Column> = emptyList()
        var lastPage = -1

        for ((i, line) in lines.withIndex()) {
            if (line.page != lastPage) {
                lastPage = line.page
                headerByPage[line.page]?.let { columns = it.second }
            }
            val header = headerByPage[line.page]
            if (header != null && i <= header.first) continue // above or at the header
            if (header != null && i == header.first + 1 && isHeaderContinuation(line)) continue

            val tokens = line.words.map { it.text }
            val lower = line.text.lowercase()

            if (opening == null && (lower.contains("opening balance") || lower.contains("balance b/f") ||
                    lower.contains("balance brought forward") || lower.contains("b/f balance"))) {
                val amts = line.words.mapNotNull { AmountParser.parse(it.text) }
                if (amts.isNotEmpty()) {
                    val a = amts.last()
                    opening = if (a.negative || a.marker == Direction.DEBIT) -a.minor else a.minor
                }
                // A summary block row like "Opening Balance ... " is not a transaction.
                if (dates.parseAt(tokens) == null) { current = null; continue }
            }

            val hit = if (header == null && headerFound && columns.isEmpty()) null else dates.parseAt(tokens)
            val startsAtLeft = hit != null && (columns.isEmpty() || line.words.first().x <= leftLimitForDate(columns))

            if (hit != null && startsAtLeft) {
                val row = RawRow(hit.date, StringBuilder(), lastY = line.y, page = line.page)
                fillRow(row, line.words.drop(hit.tokens), columns, dates)
                if (row.debit == null && row.credit == null && row.amount == null && !looksLikeTxnText(line.words.drop(hit.tokens))) {
                    current = null
                    continue
                }
                rows.add(row); seq.add(row)
                current = row
                continue
            }

            // Text above the first row of a table may be that row's narration (date printed on its last line).
            if (current == null && header != null && columns.isNotEmpty() && !isNoise(lower) &&
                line.words.none { AmountParser.parse(it.text) != null } && looksLikeTxnText(line.words)
            ) {
                seq.add(TextLine(line.words, line.y, line.page, columns, orphan = true))
                continue
            }

            // Continuation of the current row's narration (or its amounts, when banks vertically centre them).
            val cur = current ?: continue
            val sameBlock = (line.page == cur.page && line.y - cur.lastY <= maxOf(line.height * 3.5f, 14f)) ||
                (line.page == cur.page + 1 && header != null && rows.isNotEmpty() && cur === rows.last() &&
                    lines.subList(header.first + 1, i).none { dates.parseAt(it.words.map { w -> w.text }) != null })
            if (!sameBlock || isNoise(lower)) continue
            val hasMoney = line.words.any { AmountParser.parse(it.text) != null }
            if (hasMoney && (cur.debit != null || cur.credit != null || cur.amount != null)) { current = null; continue }
            if (hasMoney) fillRow(cur, line.words, columns, dates)
            else seq.add(TextLine(line.words, line.y, line.page, columns))
            cur.lastY = line.y; cur.page = line.page
        }
        assignText(seq, dates)

        val good = rows.filter { it.debit != null || it.credit != null || it.amount != null }
        if (good.size < rows.size) warnings.add("${rows.size - good.size} dated rows had no amount and were skipped.")
        return resolve(good, opening, headerFound, warnings)
    }

    /**
     * Gives each run of dateless narration lines to the row above or below. Within a run, the biggest vertical gap
     * is the border between two rows. Runs with no clear gap follow the statement's usual direction.
     */
    private fun assignText(seq: List<Any>, dates: DateParser) {
        data class Run(val prev: RawRow?, val texts: List<TextLine>, val next: RawRow?)
        val runs = ArrayList<Run>()
        var prev: RawRow? = null
        var buf = ArrayList<TextLine>()
        for (item in seq) {
            when (item) {
                is TextLine -> buf.add(item)
                is RawRow -> { if (buf.isNotEmpty()) runs.add(Run(prev, buf, item)); buf = ArrayList(); prev = item }
            }
        }
        if (buf.isNotEmpty()) runs.add(Run(prev, buf, null))

        val inf = Float.MAX_VALUE
        // For each run: how many lines (from the top) belong to the row above, or null when unclear.
        val splits = runs.map { r ->
            val t = r.texts
            val gaps = ArrayList<Float>()
            gaps += if (r.prev != null && r.prev.datePage == t.first().page) t.first().y - r.prev.dateY else inf
            for (k in 1 until t.size) gaps += if (t[k].page == t[k - 1].page) t[k].y - t[k - 1].y else inf
            gaps += if (r.next != null && r.next.datePage == t.last().page) r.next.dateY - t.last().y else inf
            val finite = gaps.filter { it < inf }
            if (finite.size < 2) null else {
                val m = gaps.indices.filter { gaps[it] < inf }.maxBy { gaps[it] }
                val others = finite.sorted().dropLast(1)
                if (gaps[m] >= others.last() * 1.25f) m else null
            }
        }
        var up = 0; var down = 0
        runs.forEachIndexed { i, r -> val s = splits[i] ?: return@forEachIndexed; if (s == r.texts.size) up++ else down++ }
        val textAbove = down > up // narration mostly starts above the date line

        runs.forEachIndexed { i, r ->
            val n = r.texts.size
            var s = splits[i] ?: if (textAbove) 0 else n
            if (r.next == null) s = n
            if (r.prev == null) s = 0
            // Text that followed a summary or closing line can only open the next row, never extend the last one.
            val firstOrphan = r.texts.indexOfFirst { it.orphan }
            if (firstOrphan >= 0) s = minOf(s, firstOrphan)
            if (r.next == null && firstOrphan >= 0) {
                if (s > 0 && r.prev != null) for (t in r.texts.subList(0, s)) fillRow(r.prev, t.words, t.cols, dates)
                return@forEachIndexed
            }
            if (s > 0 && r.prev != null) for (t in r.texts.subList(0, s)) fillRow(r.prev, t.words, t.cols, dates)
            if (s < n && r.next != null) {
                val tmp = RawRow(r.next.date, StringBuilder(), lastY = 0f, page = 0)
                for (t in r.texts.subList(s, n)) fillRow(tmp, t.words, t.cols, dates)
                if (tmp.desc.isNotEmpty()) r.next.desc.insert(0, if (r.next.desc.isEmpty()) tmp.desc.toString() else tmp.desc.toString() + " ")
            }
        }
    }

    // ---------------------------------------------------------------- header

    private fun classify(phrase: String): Col? {
        val p = phrase.lowercase().replace(Regex("[^a-z/ ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (p.isEmpty()) return null
        val w = p.split(' ', '/')
        fun has(vararg k: String) = k.any { key -> w.any { it.startsWith(key) } }
        return when {
            p.contains("dr/cr") || p.contains("cr/dr") || (has("debit") && has("credit")) || p == "type" -> Col.DRCR
            has("balance", "bal") -> Col.BALANCE
            has("withdraw", "debit", "paid out", "payment") || w == listOf("dr") || w == listOf("dr", "amount") -> Col.DEBIT
            has("deposit", "credit", "paid in", "receipt") || w == listOf("cr") || w == listOf("cr", "amount") -> Col.CREDIT
            has("value") -> Col.VALUE_DATE
            has("date") || w.firstOrNull() == "dt" || p == "txn dt" || p == "tran dt" -> Col.DATE
            has("chq", "cheque", "ref", "instrument", "utr") -> Col.REF
            has("branch", "init") || w == listOf("br") || p == "sol" -> Col.OTHER
            has("narration", "description", "particular", "detail", "remark", "transaction", "desc") -> Col.DESC
            has("amount", "amt") -> Col.AMOUNT
            else -> null
        }
    }

    /** Splits a header line into phrases by horizontal gaps and classifies each. */
    fun detectHeader(line: Layout.Line, next: Layout.Line?): List<Column>? {
        val cols = phrases(line).mapNotNull { (text, l, r) -> classify(text)?.let { Column(it, l, r) } }
        val merged = ArrayList(cols)
        // Two-line headers ("Withdrawal" / "Amt."): merge classifications from the next line.
        if (next != null && next.page == line.page && next.y - line.y < line.height * 1.8f) {
            for ((text, l, r) in phrases(next)) {
                val c = classify(text) ?: continue
                if (merged.none { overlaps(it, l, r) }) merged.add(Column(c, l, r))
            }
        }
        val types = merged.map { it.type }.toSet()
        val hasDate = Col.DATE in types || Col.VALUE_DATE in types
        val hasMoney = types.any { it == Col.DEBIT || it == Col.CREDIT || it == Col.AMOUNT || it == Col.BALANCE }
        if (!hasDate || !hasMoney || types.size < 3) return null
        // If there is only a value date column, treat it as the date column.
        val fixed = if (Col.DATE !in types) merged.map { if (it.type == Col.VALUE_DATE) it.copy(type = Col.DATE) else it } else merged
        return fixed.sortedBy { it.left }
    }

    private fun overlaps(c: Column, l: Float, r: Float) = l < c.right && r > c.left

    private fun phrases(line: Layout.Line): List<Triple<String, Float, Float>> {
        val out = ArrayList<Triple<String, Float, Float>>()
        var text = StringBuilder(); var l = 0f; var r = 0f
        for (w in line.words) {
            val charW = if (w.text.isNotEmpty()) w.width / w.text.length else 4f
            if (text.isNotEmpty() && w.x - r > maxOf(charW * 1.6f, 4f)) {
                out.add(Triple(text.toString(), l, r)); text = StringBuilder()
            }
            if (text.isEmpty()) l = w.x else text.append(' ')
            text.append(w.text); r = w.right
        }
        if (text.isNotEmpty()) out.add(Triple(text.toString(), l, r))
        return out
    }

    private fun isHeaderContinuation(line: Layout.Line): Boolean {
        val t = line.text.lowercase()
        return line.words.size <= 6 && line.words.none { AmountParser.parse(it.text) != null } &&
            Regex("\\b(amt|amount|no|date|dt|balance|\\(inr\\)|\\(rs\\))\\b").containsMatchIn(t) &&
            DateParser().single(line.words.first().text) == null
    }

    private fun leftLimitForDate(cols: List<Column>): Float {
        val date = cols.firstOrNull { it.type == Col.DATE } ?: return Float.MAX_VALUE
        val nextLeft = cols.filter { it.left > date.left }.minOfOrNull { it.left } ?: Float.MAX_VALUE
        return minOf(date.right + 40f, nextLeft)
    }

    // ---------------------------------------------------------------- rows

    private val moneyCols = setOf(Col.DEBIT, Col.CREDIT, Col.AMOUNT, Col.BALANCE)

    private fun fillRow(row: RawRow, words: List<Word>, cols: List<Column>, dates: DateParser) {
        val money = ArrayList<Pair<Word, AmountParser.Amount>>()
        var i = 0
        val texts = words.map { it.text }
        while (i < words.size) {
            val w = words[i]
            // Value dates (possibly "03 May 2026" over three words) are not part of the narration.
            val dateHit = if (AmountParser.parse(w.text) == null) dates.parseAt(texts, i) else null
            if (dateHit != null) {
                val col = if (cols.isEmpty()) null else nearest(w, cols, money = false)
                if (col?.type == Col.VALUE_DATE || col?.type == Col.DATE || (cols.isEmpty() && row.desc.isEmpty())) {
                    i += dateHit.tokens; continue
                }
            }
            val a = AmountParser.parse(w.text)
            if (a != null) {
                // A separate "Cr"/"Dr" token right after an amount belongs to it.
                val nextMarker = words.getOrNull(i + 1)?.let { n -> if (n.x - w.right < 12f) AmountParser.isMarker(n.text) else null }
                val withMarker = if (a.marker == null && nextMarker != null) a.copy(marker = nextMarker) else a
                money.add(w to withMarker)
                if (nextMarker != null) i++
                i++; continue
            }
            val col = if (cols.isEmpty()) null else nearest(w, cols, money = false)
            val marker = AmountParser.isMarker(w.text)
            when {
                col?.type == Col.DRCR && marker != null -> row.amountHint = marker
                col?.type == Col.VALUE_DATE && dates.single(w.text) != null -> Unit
                col?.type == Col.DATE && dates.single(w.text) != null -> Unit
                col?.type == Col.REF && w.text.count { it.isDigit() } >= 5 -> Unit
                col?.type == Col.OTHER -> Unit
                cols.isEmpty() && dates.single(w.text) != null && row.desc.isEmpty() -> Unit
                else -> { if (row.desc.isNotEmpty()) row.desc.append(' '); row.desc.append(w.text) }
            }
            i++
        }
        if (money.isEmpty()) return

        val hasMoneyHeader = cols.any { it.type in moneyCols }
        if (hasMoneyHeader) {
            for ((w, a) in money) {
                val col = nearest(w, cols.filter { it.type in moneyCols }, money = true)
                val signed = if (a.negative) -a.minor else a.minor
                when (col.type) {
                    Col.DEBIT -> if (a.minor != 0L) row.debit = a.minor
                    Col.CREDIT -> if (a.minor != 0L) row.credit = a.minor
                    Col.BALANCE -> row.balance = if (a.marker == Direction.DEBIT) -a.minor else signed
                    else -> {
                        row.amount = a.minor
                        row.amountHint = a.marker ?: if (a.negative) Direction.DEBIT else row.amountHint
                    }
                }
            }
        } else {
            // No usable header: last amount is the balance when there are two or more.
            if (money.size >= 2) {
                val (_, b) = money.last()
                row.balance = if (b.negative || b.marker == Direction.DEBIT) -b.minor else b.minor
            }
            val txn = if (money.size >= 2) money.dropLast(1) else money
            val nonZero = txn.filter { it.second.minor != 0L }
            val (_, a) = nonZero.firstOrNull() ?: txn.first()
            row.amount = a.minor
            row.amountHint = a.marker ?: if (a.negative) Direction.DEBIT else null
        }
    }

    private fun nearest(w: Word, cols: List<Column>, money: Boolean): Column = cols.minBy { c ->
        val center = abs(w.cx - c.cx)
        if (money) minOf(center, abs(w.right - c.right)) else {
            if (w.x >= c.left - 2f && w.x <= c.right) 0f else minOf(center, abs(w.x - c.left))
        }
    }

    private fun looksLikeTxnText(words: List<Word>) = words.any { it.text.any(Char::isLetter) }

    private fun isNoise(lower: String): Boolean =
        Regex("\\b(page\\s*(no)?\\.?\\s*:?\\s*\\d|statement summary|closing balance|total|generated|end of statement|registered office|this is a computer)").containsMatchIn(lower)

    // ---------------------------------------------------------------- resolution

    private fun resolve(input: List<RawRow>, openingIn: Long?, headerFound: Boolean, warnings: MutableList<String>): ParseResult {
        if (input.isEmpty()) return ParseResult(emptyList(), openingIn, 0, 0, headerFound, warnings + "No transactions found.")
        val descending = input.first().date.isAfter(input.last().date)
        val rows = if (descending) input.reversed() else input

        var prev: Long? = openingIn
        var comparable = 0; var matched = 0
        val out = ArrayList<Transaction>()
        for (r in rows) {
            val amt: Long
            var hint: Direction?
            when {
                r.debit != null && r.credit != null -> {
                    val net = r.credit!! - r.debit!!
                    amt = abs(net); hint = if (net >= 0) Direction.CREDIT else Direction.DEBIT
                }
                r.debit != null -> { amt = r.debit!!; hint = Direction.DEBIT }
                r.credit != null -> { amt = r.credit!!; hint = Direction.CREDIT }
                else -> { amt = r.amount ?: 0L; hint = r.amountHint }
            }
            val bal = r.balance
            var dir: Direction? = null
            if (bal != null && prev != null) {
                comparable++
                val delta = bal - prev
                val asDebit = abs(delta + amt) <= 1
                val asCredit = abs(delta - amt) <= 1
                dir = when {
                    asDebit && asCredit -> hint ?: Direction.DEBIT // zero amount
                    asDebit -> Direction.DEBIT
                    asCredit -> Direction.CREDIT
                    else -> null
                }
                if (dir != null) matched++
            }
            if (dir == null && prev == null && hint == null && bal != null) {
                // First row without an opening balance: the next row's balance can't tell us, so use the words.
                hint = guessByText(r.desc.toString())
            }
            val final = dir ?: hint ?: guessByText(r.desc.toString())
            out.add(Transaction(r.date, r.desc.toString().replace(Regex("\\s+"), " ").trim(), amt, final, bal))
            prev = bal ?: prev?.let { if (final == Direction.DEBIT) it - amt else it + amt }
        }
        val opening = openingIn ?: out.firstOrNull()?.let { t -> t.balanceMinor?.let { it - t.signedMinor } }
        if (comparable >= 3 && matched < comparable) warnings.add("${comparable - matched} of $comparable rows didn't match the running balance.")
        return ParseResult(out, opening, comparable, matched, headerFound, warnings)
    }

    private fun guessByText(desc: String): Direction {
        val d = desc.lowercase()
        return if (Regex("\\b(cr|credit|salary|refund|reversal|interest|int\\.?pd|deposit|received|cashback)\\b").containsMatchIn(d) ||
            Regex("\\b(neft|imps|rtgs|upi)[ -]?cr\\b").containsMatchIn(d)) Direction.CREDIT else Direction.DEBIT
    }
}
