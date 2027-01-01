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
    val accountId: Long?,
    val txn: Transaction,
    val category: Category,
    val source: CategorySource,
    val merchant: String,
) {
    fun entry() = LedgerEntry(txn, category)
}

data class StatementInfo(val id: Long, val name: String, val importedAt: Long, val from: LocalDate?, val to: LocalDate?, val count: Int, val accountId: Long?)

/** A bank account the person keeps statements under. [bank] and [last4] come from the statement, when it shows them. */
data class Account(val id: Long, val name: String, val bank: String?, val last4: String?)

/** One category as it was before a change, so the change can be undone. */
data class CategorySnapshot(val id: Long, val category: Category, val source: CategorySource)

/** Everything is stored in a private SQLite file on the phone. */
class LedgerDb(context: Context) : SQLiteOpenHelper(context, "ledger.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE statements (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, imported_at INTEGER, from_day INTEGER, to_day INTEGER, count INTEGER, account_id INTEGER)")
        db.execSQL(ACCOUNTS_TABLE)
        db.execSQL(
            "CREATE TABLE txns (id INTEGER PRIMARY KEY AUTOINCREMENT, statement_id INTEGER, day INTEGER, description TEXT, " +
                "amount INTEGER, direction TEXT, balance INTEGER, category TEXT, source TEXT, merchant TEXT, dedup TEXT UNIQUE)"
        )
        db.execSQL("CREATE INDEX txns_day ON txns(day)")
        db.execSQL("CREATE INDEX txns_merchant ON txns(merchant)")
        db.execSQL("CREATE TABLE rules (merchant TEXT PRIMARY KEY, category TEXT, created_at INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Release 2: statements belong to accounts. Earlier statements go under one account the person can rename.
            db.execSQL(ACCOUNTS_TABLE)
            db.execSQL("ALTER TABLE statements ADD COLUMN account_id INTEGER")
            val now = System.currentTimeMillis()
            fun move(name: String, where: String) {
                val has = db.rawQuery("SELECT COUNT(*) FROM statements WHERE $where", null).use { c -> c.moveToFirst() && c.getInt(0) > 0 }
                if (!has) return
                val id = db.insert("accounts", null, ContentValues().apply { put("name", name); put("created_at", now) })
                db.execSQL("UPDATE statements SET account_id = ? WHERE $where", arrayOf<Any>(id))
            }
            val sample = BaseActivity.SAMPLE_NAME.replace("'", "''")
            move("Sample account", "name = '$sample'")
            move("My account", "account_id IS NULL")
        }
    }

    // ------------------------------------------------------------ accounts

    fun accounts(): List<Account> {
        val out = ArrayList<Account>()
        readableDatabase.rawQuery("SELECT id, name, bank, last4 FROM accounts ORDER BY created_at, id", null).use { c ->
            while (c.moveToNext()) out += Account(c.getLong(0), c.getString(1) ?: "Account", c.getString(2), c.getString(3))
        }
        return out
    }

    fun addAccount(name: String, bank: String?, last4: String?): Long = writableDatabase.insert("accounts", null, ContentValues().apply {
        put("name", name.trim().ifEmpty { "My account" }); bank?.let { put("bank", it) }; last4?.let { put("last4", it) }
        put("created_at", System.currentTimeMillis())
    })

    fun renameAccount(id: Long, name: String) {
        writableDatabase.execSQL("UPDATE accounts SET name = ? WHERE id = ?", arrayOf<Any>(name.trim().ifEmpty { "My account" }, id))
    }

    /** Fills in the bank and last digits if the account doesn't have them yet. */
    fun enrichAccount(id: Long, bank: String?, last4: String?) {
        bank?.let { writableDatabase.execSQL("UPDATE accounts SET bank = ? WHERE id = ? AND bank IS NULL", arrayOf<Any>(it, id)) }
        last4?.let { writableDatabase.execSQL("UPDATE accounts SET last4 = ? WHERE id = ? AND last4 IS NULL", arrayOf<Any>(it, id)) }
    }

    /** Deletes the account with its statements and their transactions. */
    fun deleteAccount(id: Long) {
        val db = writableDatabase
        db.execSQL("DELETE FROM txns WHERE statement_id IN (SELECT id FROM statements WHERE account_id = ?)", arrayOf<Any>(id))
        db.delete("statements", "account_id = ?", arrayOf(id.toString()))
        db.delete("accounts", "id = ?", arrayOf(id.toString()))
    }

    fun moveStatement(statementId: Long, accountId: Long) {
        writableDatabase.execSQL("UPDATE statements SET account_id = ? WHERE id = ?", arrayOf<Any>(accountId, statementId))
    }

    /** Removes accounts left with no statements. */
    fun dropEmptyAccounts() {
        writableDatabase.execSQL("DELETE FROM accounts WHERE id NOT IN (SELECT DISTINCT account_id FROM statements WHERE account_id IS NOT NULL)")
    }

    // ------------------------------------------------------------ statements

    fun addStatement(name: String, from: LocalDate?, to: LocalDate?, accountId: Long): Long {
        val v = ContentValues().apply {
            put("name", name); put("imported_at", System.currentTimeMillis()); put("account_id", accountId)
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
        readableDatabase.rawQuery("SELECT id, name, imported_at, from_day, to_day, count, account_id FROM statements ORDER BY from_day DESC, imported_at DESC", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StatementInfo(
                        c.getLong(0), c.getString(1) ?: "", c.getLong(2),
                        if (c.isNull(3)) null else LocalDate.ofEpochDay(c.getLong(3)),
                        if (c.isNull(4)) null else LocalDate.ofEpochDay(c.getLong(4)),
                        c.getInt(5),
                        if (c.isNull(6)) null else c.getLong(6),
                    )
                )
            }
        }
        return out
    }

    fun deleteStatement(id: Long) {
        writableDatabase.delete("txns", "statement_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("statements", "id = ?", arrayOf(id.toString()))
        dropEmptyAccounts()
    }

    fun deleteAll() {
        writableDatabase.delete("txns", null, null)
        writableDatabase.delete("statements", null, null)
        writableDatabase.delete("accounts", null, null)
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
        if (ids.isEmpty()) emptyList() else query("t.id IN (${ids.joinToString(",")})", null)

    fun needingAi(): List<StoredTxn> = query("t.source = ?", arrayOf(CategorySource.FALLBACK.name))

    private fun query(where: String?, args: Array<String>?): List<StoredTxn> {
        val out = ArrayList<StoredTxn>()
        val sql = "SELECT t.id, t.statement_id, t.day, t.description, t.amount, t.direction, t.balance, t.category, t.source, t.merchant, s.account_id " +
            "FROM txns t LEFT JOIN statements s ON s.id = t.statement_id" +
            (if (where != null) " WHERE $where" else "") + " ORDER BY t.day, t.id"
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val t = Transaction(
                    LocalDate.ofEpochDay(c.getLong(2)), c.getString(3) ?: "", c.getLong(4),
                    Direction.valueOf(c.getString(5)), if (c.isNull(6)) null else c.getLong(6),
                )
                out.add(
                    StoredTxn(
                        c.getLong(0), c.getLong(1), if (c.isNull(10)) null else c.getLong(10), t,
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

    /** Rows that learning a rule for [merchant] would change, as they are now. */
    fun snapshotForLearn(merchant: String, category: Category): List<CategorySnapshot> {
        val dirClause = if (category.creditOnly) " AND t.direction = '${Direction.CREDIT.name}'" else ""
        return query("t.merchant = ? AND t.source != ?$dirClause", arrayOf(merchant, CategorySource.MANUAL.name))
            .map { CategorySnapshot(it.id, it.category, it.source) }
    }

    fun restore(rows: List<CategorySnapshot>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            rows.forEach { db.execSQL("UPDATE txns SET category = ?, source = ? WHERE id = ?", arrayOf<Any>(it.category.name, it.source.name, it.id)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun setRule(merchant: String, category: Category) {
        val v = ContentValues().apply { put("merchant", merchant); put("category", category.name); put("created_at", System.currentTimeMillis()) }
        writableDatabase.insertWithOnConflict("rules", null, v, SQLiteDatabase.CONFLICT_REPLACE)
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

    companion object {
        private const val ACCOUNTS_TABLE = "CREATE TABLE accounts (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, bank TEXT, last4 TEXT, created_at INTEGER)"
    }
}
