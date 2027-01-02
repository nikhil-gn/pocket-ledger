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

    private fun categoryList() = Category.shown.filter { it != Category.REVERSED }.joinToString(", ") { it.label }

    private fun categorizeParts(items: List<Item>): Pair<String, String> {
        val system = "You sort Indian bank payments into spending categories. Reply with one line per payment, in the form id|Category, " +
            "and nothing else. Use exactly one of these categories: ${categoryList()}."
        val lines = items.joinToString("\n") { i ->
            "${i.id}|${if (i.direction == Direction.DEBIT) "out" else "in"}|${Money.format(i.amountMinor, "Rs ", decimals = false)}|${i.description.take(70)}"
        }
        val user = "Pick the closest category from the shop or person's name. Use Other only when the name gives no clue. " +
            "Salary, Interest, Refunds and Other income are only for money in.\n" +
            "Example payments:\n1|out|Rs 120|UPI to shop: Frosty Ice Creams\n2|out|Rs 640|UPI to shop: Sunrise Rice Traders\n3|out|Rs 300|UPI to shop: Lakeview Pharma\n4|out|Rs 5000|UPI to person: K Mohan\n" +
            "Example reply:\n1|Food & dining\n2|Groceries & household\n3|Health & medical\n4|Transfers to family & friends\n\n" +
            "Payments:\n$lines"
        return system to user
    }

    /** The question in Qwen's chat format. */
    fun categorize(items: List<Item>): String = categorizeParts(items).let { (s, u) -> chat(s, u) }

    /** The same question as plain text, for model files that add their own chat format. */
    fun categorizePlain(items: List<Item>): String = categorizeParts(items).let { (s, u) -> "$s\n\n$u\n\nReply:\n" }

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

    /**
     * Reads the model's reply leniently: "1|Food & dining", "1. Food", "1) Food", "1 - Food", a reply that repeats the
     * payment before the category, or, when no line has an id, one category per line in the payments' order.
     */
    fun parseCategories(response: String, items: List<Item>): Map<Int, Category> {
        val byId = items.associateBy { it.id }
        val out = HashMap<Int, Category>()
        val text = response.replace("<|im_end|>", "").replace("```", "")
        val loose = ArrayList<Category>()
        for (raw in text.lines()) {
            val line = raw.trim().trimStart('-', '*', '•', ' ')
            if (line.isEmpty()) continue
            val m = Regex("""^\D{0,3}?(\d+)\s*[|:)\-.=]\s*(.+?)\s*$""").find(line)
            val cat = m?.let { categoryIn(it.groupValues[2]) } ?: categoryIn(line)
            if (m != null && cat != null) {
                val item = byId[m.groupValues[1].toInt()]
                if (item != null && cat.allowedFor(item.direction)) { out[item.id] = cat; continue }
            }
            if (m == null && cat != null) loose += cat
        }
        if (out.isEmpty() && loose.size == items.size) {
            items.forEachIndexed { i, item -> if (loose[i].allowedFor(item.direction)) out[item.id] = loose[i] }
        }
        return out
    }

    /** The category named in a piece of a reply: its last field first, then any category label inside it. */
    private fun categoryIn(s: String): Category? {
        val parts = s.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        parts.lastOrNull()?.let { p -> Category.fromLabel(p)?.let { if (p.length <= 40) return it } }
        val low = s.lowercase()
        return Category.entries.sortedByDescending { it.label.length }.firstOrNull { low.contains(it.label.lowercase()) }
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
