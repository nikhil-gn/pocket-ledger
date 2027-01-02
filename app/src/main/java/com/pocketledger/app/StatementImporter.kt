package com.pocketledger.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.pocketledger.core.AccountDetector
import com.pocketledger.core.AccountGuess
import com.pocketledger.core.Categorizer
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Layout
import com.pocketledger.core.LlmPrompts
import com.pocketledger.core.ParseResult
import com.pocketledger.core.Reversals
import com.pocketledger.core.StatementParser
import com.pocketledger.core.Transaction
import com.pocketledger.core.needsCategory

/**
 * PDF -> words -> transactions -> categories -> database.
 * Rules first; Qwen only for layouts the parser can't read and for rows no rule matched.
 */
class StatementImporter(private val context: Context) {

    data class Outcome(
        val fileName: String,
        val found: Int,
        val added: Int,
        val duplicates: Int,
        val result: ParseResult,
        val usedOcr: Boolean,
        val usedAiForLayout: Boolean,
        val aiLabelled: Int,
        val notes: List<String>,
        val unsorted: Int = 0,
    )

    /** One category change made by Qwen, kept so it can be undone. */
    data class Change(val id: Long, val before: Category, val beforeSource: CategorySource, val after: Category)

    private val db get() = context.app.db

    companion object {
        /** Whether the plain-text question worked better last time, so the next batch tries it first. */
        @Volatile private var plainFirst = false
    }
    private val prefs get() = context.app.prefs

    /** A statement read from its PDF but not saved yet, so the person can pick the account first. */
    data class Parsed(
        val fileName: String,
        val result: ParseResult,
        val usedOcr: Boolean,
        val usedAiForLayout: Boolean,
        val notes: List<String>,
        val guess: AccountGuess,
    )

    suspend fun read(uri: Uri, password: String?, nameOverride: String? = null, progress: (String) -> Unit): Parsed {
        val name = nameOverride ?: displayName(uri)
        val notes = ArrayList<String>()
        val extracted = PdfTextExtractor(context).extract(uri, password, progress)
        if (extracted.usedOcr) notes.add("This looked like a scanned PDF, so I read it with on-device text recognition.")

        progress("Finding transactions")
        var result = StatementParser().parse(extracted.words)
        var usedAi = false
        if (!result.looksReliable && prefs.aiParsing && ModelStore.isReady(context)) {
            progress("Layout not recognised, asking Qwen")
            val ai = parseWithQwen(extracted.words, progress)
            if (ai.size > result.transactions.size) {
                result = ParseResult(ai, null, 0, 0, false, listOf("Rows were read by Qwen; please spot-check them."))
                usedAi = true
            }
        }
        notes.addAll(result.warnings)
        val firstPage = extracted.words.filter { it.page == (extracted.words.minOfOrNull { w -> w.page } ?: 0) }
        val guess = runCatching { AccountDetector.detect(Layout.lines(firstPage).map { it.text }) }.getOrDefault(AccountGuess(null, null, null))
        return Parsed(name, result, extracted.usedOcr, usedAi, notes, guess)
    }

    suspend fun save(p: Parsed, accountId: Long, progress: (String) -> Unit): Outcome {
        val txns = p.result.transactions
        val notes = ArrayList(p.notes)
        if (txns.isEmpty()) return Outcome(p.fileName, 0, 0, 0, p.result, p.usedOcr, p.usedAiForLayout, 0, notes)
        progress("Sorting into categories")
        val categorizer = Categorizer(db.rules())
        val labelled = txns.map { t ->
            val c = categorizer.byRules(t) ?: categorizer.fallback(t)
            t to (c.category to c.source)
        }
        // A payment that failed and came back is neither spend nor a refund.
        val mutable = labelled.toMutableList()
        for ((d, c) in Reversals.find(txns)) {
            mutable[d] = mutable[d].first to (Category.REVERSED to CategorySource.RULE)
            mutable[c] = mutable[c].first to (Category.REVERSED to CategorySource.RULE)
        }
        db.enrichAccount(accountId, p.guess.bank, p.guess.last4)
        val statementId = db.addStatement(p.fileName, p.result.fromDate, p.result.toDate, accountId)
        val ids = db.insertTxns(statementId, mutable)
        db.setStatementCount(statementId, ids.size)

        // Smart sorting runs afterwards in the background (SmartSortingService), so saving takes seconds.
        val aiCount = 0
        val unsorted = db.byIds(ids).count { needsCategory(it.category, it.source) }
        return Outcome(p.fileName, txns.size, ids.size, txns.size - ids.size, p.result, p.usedOcr, p.usedAiForLayout, aiCount, notes, unsorted)
    }

    /** Asks Qwen to label rows that no rule matched, a few at a time. Returns how many it labelled. */
    /**
     * Asks Qwen to label rows that no rule matched. Rows are grouped by payee, so one answer covers every payment
     * to the same payee, and each payee is described briefly. Returns how many rows it changed.
     */
    suspend fun labelWithQwen(
        rows: List<StoredTxn>,
        progress: (String) -> Unit,
        changes: MutableList<Change>? = null,
        onDone: (Int) -> Unit = {},
    ): Int {
        val groups = rows.groupBy { (it.merchant.ifBlank { it.txn.description }) to it.txn.direction }.values.toList()
        var done = 0; var payeesDone = 0; var labelled = 0
        for (batch in groups.chunked(10)) {
            progress("Sorting payees ${payeesDone + 1} to ${payeesDone + batch.size} of ${groups.size} (${rows.size} payments)")
            val items = batch.mapIndexed { i, g ->
                val r = g.first()
                val typical = g.map { it.txn.amountMinor }.sorted()[g.size / 2]
                LlmPrompts.Item(i + 1, LlmPrompts.shortLabel(r.txn.description) + (if (g.size > 1) " (${g.size} payments)" else ""), r.txn.direction, typical)
            }
            val picks = ask(items, "Payees ${payeesDone + 1} to ${payeesDone + batch.size}")
            for ((id, cat) in picks) {
                if (cat == Category.OTHER) continue
                for (row in batch[id - 1]) {
                    if (!cat.allowedFor(row.txn.direction) || cat == row.category) continue
                    db.setCategory(row.id, cat, CategorySource.AI)
                    changes?.add(Change(row.id, row.category, row.source, cat))
                    labelled++
                }
            }
            done += batch.sumOf { it.size }
            payeesDone += batch.size
            onDone(done)
        }
        return labelled
    }

    /** Asks about one batch. If the reply can't be read, asks once more as plain text (some model files add their own chat format). */
    private suspend fun ask(items: List<LlmPrompts.Item>, title: String): Map<Int, Category> {
        suspend fun once(plain: Boolean): Map<Int, Category> {
            val prompt = if (plain) LlmPrompts.categorizePlain(items) else LlmPrompts.categorize(items)
            val t0 = System.currentTimeMillis()
            val answer = runCatching { Qwen.generate(context, prompt) }.getOrElse {
                throw IllegalStateException("Qwen couldn't run: ${it.message}", it)
            }
            SmartSortLog.add(title + if (plain) " (plain)" else "", prompt, answer, System.currentTimeMillis() - t0)
            return LlmPrompts.parseCategories(answer, items)
        }
        val first = once(plainFirst)
        if (first.isNotEmpty()) return first
        val second = once(!plainFirst)
        if (second.isNotEmpty()) plainFirst = !plainFirst
        return second
    }

    private suspend fun parseWithQwen(words: List<com.pocketledger.core.Word>, progress: (String) -> Unit): List<Transaction> {
        val lines = Layout.lines(words).map { it.text }
        val chunks = LlmPrompts.chunks(lines)
        val rows = ArrayList<LlmPrompts.LlmRow>()
        chunks.forEachIndexed { i, chunk ->
            progress("Qwen is reading part ${i + 1} of ${chunks.size}")
            rows += LlmPrompts.parseRows(Qwen.generate(context, LlmPrompts.extractRows(chunk)))
        }
        return LlmPrompts.toTransactions(rows)
    }

    private fun displayName(uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "statement.pdf"
            }
        }
        return uri.lastPathSegment ?: "statement.pdf"
    }
}
