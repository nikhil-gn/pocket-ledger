package com.pocketledger.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.pocketledger.core.Categorizer
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Layout
import com.pocketledger.core.LlmPrompts
import com.pocketledger.core.ParseResult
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
    private val prefs get() = context.app.prefs

    suspend fun import(uri: Uri, password: String?, nameOverride: String? = null, progress: (String) -> Unit): Outcome {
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
        val txns = result.transactions
        if (txns.isEmpty()) return Outcome(name, 0, 0, 0, result, extracted.usedOcr, usedAi, 0, notes)

        progress("Sorting into categories")
        val categorizer = Categorizer(db.rules())
        val labelled = txns.map { t ->
            val c = categorizer.byRules(t) ?: categorizer.fallback(t)
            t to (c.category to c.source)
        }
        val statementId = db.addStatement(name, result.fromDate, result.toDate)
        val ids = db.insertTxns(statementId, labelled)
        db.setStatementCount(statementId, ids.size)

        var aiCount = 0
        if (prefs.aiCategories && ModelStore.isReady(context)) {
            aiCount = runCatching { labelWithQwen(db.byIds(ids).filter { needsCategory(it.category, it.source) }, progress) }
                .getOrElse { notes.add("Smart sorting couldn't run this time: ${it.message}"); 0 }
        }
        val unsorted = db.byIds(ids).count { needsCategory(it.category, it.source) }
        return Outcome(name, txns.size, ids.size, txns.size - ids.size, result, extracted.usedOcr, usedAi, aiCount, notes, unsorted)
    }

    /** Asks Qwen to label rows that no rule matched, a few at a time. Returns how many it labelled. */
    suspend fun labelWithQwen(
        rows: List<StoredTxn>,
        progress: (String) -> Unit,
        changes: MutableList<Change>? = null,
        onDone: (Int) -> Unit = {},
    ): Int {
        var done = 0; var labelled = 0
        for (batch in rows.chunked(8)) {
            progress("Sorting ${done + 1} to ${done + batch.size} of ${rows.size} payments")
            val items = batch.mapIndexed { i, r -> LlmPrompts.Item(i + 1, r.txn.description, r.txn.direction, r.txn.amountMinor) }
            val answer = runCatching { Qwen.generate(context, LlmPrompts.categorize(items)) }.getOrElse {
                throw IllegalStateException("Qwen couldn't run: ${it.message}", it)
            }
            val picks = LlmPrompts.parseCategories(answer, items)
            for ((id, cat) in picks) {
                if (cat == Category.OTHER) continue
                val row = batch[id - 1]
                if (!cat.allowedFor(row.txn.direction) || cat == row.category) continue
                db.setCategory(row.id, cat, CategorySource.AI)
                changes?.add(Change(row.id, row.category, row.source, cat))
                labelled++
            }
            done += batch.size
            onDone(done)
        }
        return labelled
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
