package com.pocketledger.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.pocketledger.core.Glyph
import com.pocketledger.core.Layout
import com.pocketledger.core.Word
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File

class PasswordNeededException(val wrongPassword: Boolean) : Exception("This PDF is password protected")

/** Reads positioned words from a statement PDF, entirely on the phone. */
class PdfTextExtractor(private val context: Context) {

    data class Extracted(val words: List<Word>, val usedOcr: Boolean, val pages: Int)

    fun extract(uri: Uri, password: String?, onProgress: (String) -> Unit): Extracted {
        val doc = open(uri, password)
        doc.use { d ->
            val pages = d.numberOfPages
            val glyphs = ArrayList<Glyph>()
            for (p in 1..pages) {
                onProgress("Reading page $p of $pages")
                val stripper = object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        glyphs.add(
                            Glyph(text.unicode ?: "", text.xDirAdj, text.yDirAdj, text.widthDirAdj, text.heightDir, text.widthOfSpace, p - 1)
                        )
                    }
                }
                stripper.startPage = p
                stripper.endPage = p
                stripper.getText(d)
            }
            val words = Layout.wordsFromGlyphs(glyphs)
            // Scanned statements have (almost) no text layer: fall back to on-device OCR.
            if (words.size < pages * 15) {
                val ocr = ocr(d, onProgress)
                if (ocr.size > words.size) return Extracted(ocr, true, pages)
            }
            return Extracted(words, false, pages)
        }
    }

    private fun open(uri: Uri, password: String?): PDDocument {
        val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("Couldn't open the file")
        return input.use {
            try {
                if (password.isNullOrEmpty()) PDDocument.load(it) else PDDocument.load(it, password)
            } catch (e: InvalidPasswordException) {
                throw PasswordNeededException(wrongPassword = !password.isNullOrEmpty())
            }
        }
    }

    /** Renders each page to a bitmap and runs ML Kit text recognition. Coordinates are mapped back to PDF points. */
    private fun ocr(doc: PDDocument, onProgress: (String) -> Unit): List<Word> {
        // PdfRenderer can't open encrypted files, so render from a decrypted temporary copy.
        val tmp = File(context.cacheDir, "ocr-${System.nanoTime()}.pdf")
        try {
            if (doc.isEncrypted) doc.setAllSecurityToBeRemoved(true)
            doc.save(tmp)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val out = ArrayList<Word>()
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for (i in 0 until renderer.pageCount) {
                        onProgress("Scanning page ${i + 1} of ${renderer.pageCount}")
                        renderer.openPage(i).use { page ->
                            val scale = 2.5f
                            val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val result = Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)))
                            for (block in result.textBlocks) for (line in block.lines) for (el in line.elements) {
                                val box = el.boundingBox ?: continue
                                out.add(
                                    Word(
                                        el.text, box.left / scale, box.bottom / scale, box.width() / scale,
                                        box.height() / scale * 0.7f, i,
                                    )
                                )
                            }
                            bmp.recycle()
                        }
                    }
                }
            }
            recognizer.close()
            return out
        } finally {
            tmp.delete()
        }
    }
}
