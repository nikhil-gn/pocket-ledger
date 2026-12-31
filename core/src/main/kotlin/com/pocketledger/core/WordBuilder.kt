package com.pocketledger.core

/** Groups positioned words into visual lines, and rebuilds words from glyphs. */
object Layout {

    data class Line(val page: Int, val y: Float, val words: List<Word>) {
        val text: String get() = words.joinToString(" ") { it.text }
        val height: Float get() = words.maxOfOrNull { it.height } ?: 8f
    }

    fun lines(words: List<Word>): List<Line> {
        val out = ArrayList<Line>()
        for ((page, pw) in words.groupBy { it.page }.toSortedMap()) {
            val sorted = pw.sortedWith(compareBy({ it.y }, { it.x }))
            val medianH = sorted.map { it.height }.sorted().let { if (it.isEmpty()) 8f else it[it.size / 2] }
            val tol = maxOf(1.5f, medianH * 0.45f)
            var cur = ArrayList<Word>()
            var curY = Float.NaN
            for (w in sorted) {
                if (cur.isEmpty() || kotlin.math.abs(w.y - curY) <= tol) {
                    cur.add(w)
                    if (cur.size == 1) curY = w.y
                } else {
                    out.add(Line(page, curY, cur.sortedBy { it.x }))
                    cur = arrayListOf(w); curY = w.y
                }
            }
            if (cur.isNotEmpty()) out.add(Line(page, curY, cur.sortedBy { it.x }))
        }
        return out
    }

    /**
     * Rebuilds words from glyphs: a new word starts at whitespace or at a horizontal gap
     * wider than about half a space. Duplicate glyphs drawn on top of each other (fake bold) are dropped.
     */
    fun wordsFromGlyphs(glyphs: List<Glyph>): List<Word> {
        val out = ArrayList<Word>()
        for ((page, pg) in glyphs.groupBy { it.page }.toSortedMap()) {
            val sorted = pg.sortedWith(compareBy({ it.y }, { it.x }))
            val medianH = sorted.map { it.height }.sorted().let { if (it.isEmpty()) 8f else it[it.size / 2] }
            val tol = maxOf(1.5f, medianH * 0.45f)
            val rows = ArrayList<MutableList<Glyph>>()
            var curY = Float.NaN
            for (g in sorted) {
                if (rows.isEmpty() || kotlin.math.abs(g.y - curY) > tol) { rows.add(mutableListOf(g)); curY = g.y }
                else rows.last().add(g)
            }
            for (row in rows) {
                val src = row.sortedBy { it.x }
                val sb = StringBuilder()
                var x0 = 0f; var right = 0f; var h = 0f; var y = 0f
                var last: Glyph? = null
                fun flush() {
                    if (sb.isNotBlank()) out.add(Word(sb.toString(), x0, y, right - x0, h, page))
                    sb.setLength(0); last = null
                }
                for (g in src) {
                    val prev = last
                    if (prev != null && g.text == prev.text && kotlin.math.abs(g.x - prev.x) < 0.5f) continue
                    if (g.text.isBlank()) { flush(); continue }
                    val gapLimit = maxOf(g.spaceWidth * 0.5f, g.height * 0.12f, 0.8f)
                    if (prev != null && g.x - (prev.x + prev.width) > gapLimit) flush()
                    if (sb.isEmpty()) { x0 = g.x; h = g.height; y = g.y; right = g.x + g.width }
                    sb.append(g.text)
                    right = maxOf(right, g.x + g.width)
                    h = maxOf(h, g.height)
                    last = g
                }
                flush()
            }
        }
        return out
    }
}
