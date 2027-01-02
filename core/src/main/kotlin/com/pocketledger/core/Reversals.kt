package com.pocketledger.core

/**
 * Finds payments that failed and came back: a debit and a later credit for the same amount within a week,
 * where the credit says it is a reversal or refund, or both carry the same long reference number.
 * Returns pairs of indexes into [txns] (debit, credit). Each transaction is used at most once.
 */
object Reversals {
    private val refNo = Regex("\\d{10,}")
    private val reversalWords = Regex("(?i)\\b(rev|reversal|reversed|refund|return|returned|failed|fail|ret)\\b")

    fun find(txns: List<Transaction>): List<Pair<Int, Int>> {
        val used = HashSet<Int>()
        val out = ArrayList<Pair<Int, Int>>()
        val debits = txns.indices.filter { txns[it].direction == Direction.DEBIT }
        for (c in txns.indices) {
            val cr = txns[c]
            if (cr.direction != Direction.CREDIT) continue
            val crRefs = refNo.findAll(cr.description).map { it.value }.toSet()
            val looksReversal = reversalWords.containsMatchIn(cr.description)
            val match = debits.filter { d ->
                d !in used && txns[d].amountMinor == cr.amountMinor &&
                    !txns[d].date.isAfter(cr.date) && !txns[d].date.isBefore(cr.date.minusDays(7))
            }.firstOrNull { d ->
                val dbRefs = refNo.findAll(txns[d].description).map { it.value }.toSet()
                crRefs.intersect(dbRefs).isNotEmpty() || looksReversal
            } ?: continue
            used += match; used += c
            out += match to c
        }
        return out
    }
}
