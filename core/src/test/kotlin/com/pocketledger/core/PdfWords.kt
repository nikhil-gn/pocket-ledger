package com.pocketledger.core

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.io.File

/** Desktop (Apache PDFBox) twin of the app's PdfTextExtractor, used only by tests. */
object PdfWords {
    fun read(file: File): List<Word> = PDDocument.load(file).use { doc ->
        val glyphs = ArrayList<Glyph>()
        for (p in 1..doc.numberOfPages) {
            val stripper = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    glyphs.add(Glyph(text.unicode ?: "", text.xDirAdj, text.yDirAdj, text.widthDirAdj,
                        text.heightDir, text.widthOfSpace, p - 1))
                }
            }
            stripper.startPage = p; stripper.endPage = p
            stripper.getText(doc)
        }
        Layout.wordsFromGlyphs(glyphs)
    }
}
