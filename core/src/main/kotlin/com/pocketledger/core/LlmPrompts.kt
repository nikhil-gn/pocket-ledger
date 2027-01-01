package com.pocketledger.core

import java.time.LocalDate

/**
 * Prompts and lenient response parsers for a small on-device Qwen model.
 * Kept as plain text in/out so they can be tested without a model.
 * Small models are unreliable at JSON, so answers are asked for as one "id|value" line each.
 */
object LlmPrompts {

    /** Qwen chat template (ChatML). */
    fun chat(system: String, user: String): String =
        "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n"

    data class Item(val id: Int, val description: String, val direction: Direction, val amountMinor: Long)

    fun categorize(items: List<Item>): String {
        val cats = Category.entries.joinToString(", ") { it.label }
        val system = "You label Indian bank transactions with a spending category. Answer only with lines of the form id|Category. Use exactly one of these categories: $cats."
        val lines = items.joinToString("\n") { i ->
            "${i.id}|${if (i.direction == Direction.DEBIT) "out" else "in"}|${Money.format(i.amountMinor, "Rs ", decimals = false)}|${i.description.take(70)}"
        }
        val user = "Label each transaction. Salary, Interest and Refunds are only for money in.\n" +
            "Example answer:\n1|Food & dining\n2|Transfers\n\nTransactions:\n$lines"
        return chat(system, user)
    }

    /**
     * A short description for the model: how it was paid and to whom ("UPI to shop: Sri Durga Provisions"),
     * instead of the bank's full text with reference numbers. Fewer words to read makes each answer faster.
     */
    fun shortLabel(narration: String): String {
        val p = PayeeParser.parse(narration)
        val how = when (p.merchant) { true -> "UPI to shop"; false -> "UPI to person"; null -> p.method }
        val generic = p.name.isBlank() || p.name.equals("UPI payment", true) || p.name.length < 3
        return if (generic) narration.replace(Regex("\\d{6,}"), "").replace(Regex("\\s+"), " ").trim().take(60) else "$how: ${p.name}"
    }

    fun parseCategories(response: String, items: List<Item>): Map<Int, Category> {
        val byId = items.associateBy { it.id }
        val out = HashMap<Int, Category>()
        for (line in response.lines()) {
            val m = Regex("""^\s*\D{0,3}?(\d+)\s*[|:)\-.]\s*(.+?)\s*$""").find(line) ?: continue
            val id = m.groupValues[1].toInt()
            val item = byId[id] ?: continue
            val label = m.groupValues[2].split('|').last()
            val cat = Category.fromLabel(label) ?: continue
            if (cat.allowedFor(item.direction)) out[id] = cat
        }
        return out
    }

    /** Fallback for layouts the pattern parser can't read: ask the model to rewrite rows as pipe-separated lines. */
    fun extractRows(textChunk: String): String {
        val system = "You convert bank statement text into rows. Output one line per transaction: DD/MM/YYYY|description|debit|credit|balance. Leave a field empty if missing. Output nothing else."
        val user = "Statement text:\n$textChunk"
        return chat(system, user)
    }

    data class LlmRow(val date: LocalDate, val description: String, val debit: Long?, val credit: Long?, val balance: Long?)

    fun parseRows(response: String): List<LlmRow> {
        val dates = DateParser(dayFirst = true)
        val out = ArrayList<LlmRow>()
        for (line in response.lines()) {
            val parts = line.split('|').map { it.trim() }
            if (parts.size < 3) continue
            val date = dates.single(parts[0]) ?: continue
            fun money(i: Int) = parts.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { AmountParser.parse(it.replace(" ", ""))?.minor }
            val debit = money(2); val credit = money(3); val bal = money(4)
            if (debit == null && credit == null) continue
            out.add(LlmRow(date, parts[1], debit, credit, bal))
        }
        return out
    }

    /** Converts model rows into transactions, letting the running balance correct debit/credit mix-ups. */
    fun toTransactions(rows: List<LlmRow>): List<Transaction> {
        var prev: Long? = null
        return rows.map { r ->
            val amt = r.debit ?: r.credit ?: 0L
            var dir = if (r.debit != null) Direction.DEBIT else Direction.CREDIT
            if (r.balance != null && prev != null) {
                val delta = r.balance - prev!!
                if (kotlin.math.abs(delta + amt) <= 1) dir = Direction.DEBIT
                else if (kotlin.math.abs(delta - amt) <= 1) dir = Direction.CREDIT
            }
            prev = r.balance ?: prev
            Transaction(r.date, r.description, amt, dir, r.balance)
        }
    }

    /** Splits page text into chunks small enough for a ~1,280 token context. */
    fun chunks(lines: List<String>, maxChars: Int = 1400): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder()
        for (l in lines) {
            if (sb.length + l.length > maxChars && sb.isNotEmpty()) { out.add(sb.toString()); sb.setLength(0) }
            sb.append(l).append('\n')
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }
}
