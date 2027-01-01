package com.pocketledger.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.pocketledger.core.Category
import com.pocketledger.core.CategorySource
import com.pocketledger.core.Direction
import com.pocketledger.core.LedgerEntry
import com.pocketledger.core.MerchantKey
import com.pocketledger.core.Transaction
import java.time.LocalDate

data class StoredTxn(
    val id: Long,
    val statementId: Long,
    val txn: Transaction,
    val category: Category,
    val source: CategorySource,
    val merchant: String,
) {
    fun entry() = LedgerEntry(txn, category)
}

data class StatementInfo(val id: Long, val name: String, val importedAt: Long, val from: LocalDate?, val to: LocalDate?, val count: Int)

/** Everything is stored in a private SQLite file on the phone. */
class LedgerDb(context: Context) : SQLiteOpenHelper(context, "ledger.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE statements (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, imported_at INTEGER, from_day INTEGER, to_day INTEGER, count INTEGER)")
        db.execSQL(
            "CREATE TABLE txns (id INTEGER PRIMARY KEY AUTOINCREMENT, statement_id INTEGER, day INTEGER, description TEXT, " +
                "amount INTEGER, direction TEXT, balance INTEGER, category TEXT, source TEXT, merchant TEXT, dedup TEXT UNIQUE)"
        )
        db.execSQL("CREATE INDEX txns_day ON txns(day)")
        db.execSQL("CREATE INDEX txns_merchant ON txns(merchant)")
        db.execSQL("CREATE TABLE rules (merchant TEXT PRIMARY KEY, category TEXT, created_at INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // ------------------------------------------------------------ statements

    fun addStatement(name: String, from: LocalDate?, to: LocalDate?): Long {
        val v = ContentValues().apply {
            put("name", name); put("imported_at", System.currentTimeMillis())
            from?.let { put("from_day", it.toEpochDay()) }; to?.let { put("to_day", it.toEpochDay()) }
            put("count", 0)
        }
        return writableDatabase.insert("statements", null, v)
    }

    fun setStatementCount(id: Long, count: Int) {
        writableDatabase.execSQL("UPDATE statements SET count = ? WHERE id = ?", arrayOf<Any>(count, id))
    }

    fun statements(): List<StatementInfo> {
        val out = ArrayList<StatementInfo>()
        readableDatabase.rawQuery("SELECT id, name, imported_at, from_day, to_day, count FROM statements ORDER BY imported_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StatementInfo(
                        c.getLong(0), c.getString(1) ?: "", c.getLong(2),
                        if (c.isNull(3)) null else LocalDate.ofEpochDay(c.getLong(3)),
                        if (c.isNull(4)) null else LocalDate.ofEpochDay(c.getLong(4)),
                        c.getInt(5),
                    )
                )
            }
        }
        return out
    }

    fun deleteStatement(id: Long) {
        writableDatabase.delete("txns", "statement_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("statements", "id = ?", arrayOf(id.toString()))
    }

    fun deleteAll() {
        writableDatabase.delete("txns", null, null)
        writableDatabase.delete("statements", null, null)
        writableDatabase.delete("rules", null, null)
    }

    // ------------------------------------------------------------ transactions

    /** Inserts rows, skipping any already stored from an overlapping statement. Returns ids of new rows. */
    fun insertTxns(statementId: Long, rows: List<Pair<Transaction, Pair<Category, CategorySource>>>): List<Long> {
        val db = writableDatabase
        val ids = ArrayList<Long>()
        db.beginTransaction()
        try {
            for ((t, cat) in rows) {
                val v = ContentValues().apply {
                    put("statement_id", statementId)
                    put("day", t.date.toEpochDay())
                    put("description", t.description)
                    put("amount", t.amountMinor)
                    put("direction", t.direction.name)
                    t.balanceMinor?.let { put("balance", it) }
                    put("category", cat.first.name)
                    put("source", cat.second.name)
                    put("merchant", MerchantKey.of(t.description))
                    put("dedup", t.dedupKey())
                }
                val id = db.insertWithOnConflict("txns", null, v, SQLiteDatabase.CONFLICT_IGNORE)
                if (id > 0) ids.add(id)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ids
    }

    fun all(): List<StoredTxn> = query(null, null)

    fun byIds(ids: List<Long>): List<StoredTxn> =
        if (ids.isEmpty()) emptyList() else query("id IN (${ids.joinToString(",")})", null)

    fun needingAi(): List<StoredTxn> = query("source = ?", arrayOf(CategorySource.FALLBACK.name))

    private fun query(where: String?, args: Array<String>?): List<StoredTxn> {
        val out = ArrayList<StoredTxn>()
        val sql = "SELECT id, statement_id, day, description, amount, direction, balance, category, source, merchant FROM txns" +
            (if (where != null) " WHERE $where" else "") + " ORDER BY day, id"
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val t = Transaction(
                    LocalDate.ofEpochDay(c.getLong(2)), c.getString(3) ?: "", c.getLong(4),
                    Direction.valueOf(c.getString(5)), if (c.isNull(6)) null else c.getLong(6),
                )
                out.add(
                    StoredTxn(
                        c.getLong(0), c.getLong(1), t,
                        runCatching { Category.valueOf(c.getString(7)) }.getOrDefault(Category.OTHER),
                        runCatching { CategorySource.valueOf(c.getString(8)) }.getOrDefault(CategorySource.FALLBACK),
                        c.getString(9) ?: "",
                    )
                )
            }
        }
        return out
    }

    /**
     * Re-runs the current rules over rows the person didn't set, and refreshes merchant keys.
     * Used once after an update that improves the rules (for example UPI shop payments).
     */
    fun recategorizeAutomatic() {
        val c = com.pocketledger.core.Categorizer(rules())
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (s in all()) {
                val merchant = MerchantKey.of(s.txn.description)
                if (s.source == CategorySource.RULE || s.source == CategorySource.FALLBACK) {
                    val r = c.categorize(s.txn)
                    db.execSQL("UPDATE txns SET category = ?, source = ?, merchant = ? WHERE id = ?", arrayOf<Any>(r.category.name, r.source.name, merchant, s.id))
                } else {
                    db.execSQL("UPDATE txns SET merchant = ? WHERE id = ?", arrayOf<Any>(merchant, s.id))
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun setCategory(id: Long, category: Category, source: CategorySource) {
        writableDatabase.execSQL("UPDATE txns SET category = ?, source = ? WHERE id = ?", arrayOf<Any>(category.name, source.name, id))
    }

    /** How many other rows share this merchant and were not set by hand. */
    fun similarCount(merchant: String, exceptId: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM txns WHERE merchant = ? AND id != ? AND source != ?",
            arrayOf(merchant, exceptId.toString(), CategorySource.MANUAL.name),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    // ------------------------------------------------------------ learned rules

    /** Saves a correction as a rule and re-labels earlier rows from the same merchant (except hand-set ones). */
    fun learn(merchant: String, category: Category) {
        val v = ContentValues().apply { put("merchant", merchant); put("category", category.name); put("created_at", System.currentTimeMillis()) }
        writableDatabase.insertWithOnConflict("rules", null, v, SQLiteDatabase.CONFLICT_REPLACE)
        // Credit-only categories (like Salary) are applied to money-in rows only.
        val dirClause = if (category.creditOnly) " AND direction = '${Direction.CREDIT.name}'" else ""
        writableDatabase.execSQL(
            "UPDATE txns SET category = ?, source = ? WHERE merchant = ? AND source != ?$dirClause",
            arrayOf<Any>(category.name, CategorySource.LEARNED.name, merchant, CategorySource.MANUAL.name),
        )
    }

    fun rules(): Map<String, Category> {
        val out = LinkedHashMap<String, Category>()
        readableDatabase.rawQuery("SELECT merchant, category FROM rules ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) runCatching { out[c.getString(0)] = Category.valueOf(c.getString(1)) }
        }
        return out
    }

    fun deleteRule(merchant: String) {
        writableDatabase.delete("rules", "merchant = ?", arrayOf(merchant))
    }
}
