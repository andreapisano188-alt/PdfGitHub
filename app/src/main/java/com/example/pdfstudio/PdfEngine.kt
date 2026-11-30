package com.example.pdfstudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * - PdfRenderer (Android) disegna le pagine
 * - PdfBox-Android estrae il testo con le posizioni e scrive annotazioni e note nel PDF
 */
class PdfEngine(private val context: Context) {

    private var workFile: File? = null
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val lock = Mutex()

    var pageSizes: List<Pair<Float, Float>> = emptyList()
        private set

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    suspend fun open(uri: Uri) = withContext(Dispatchers.IO) {
        close()
        val f = File(context.cacheDir, "work_${System.nanoTime()}.pdf")
        val input = context.contentResolver.openInputStream(uri) ?: error("File non leggibile")
        input.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        val d = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val r = PdfRenderer(d)
            pageSizes = List(r.pageCount) { i ->
                r.openPage(i).use { Pair(it.width.toFloat(), it.height.toFloat()) }
            }
            renderer = r
            pfd = d
            workFile = f
        } catch (e: Exception) {
            d.close(); f.delete()
            throw e
        }
    }

    fun close() {
        cache.evictAll()
        renderer?.close(); renderer = null
        pfd?.close(); pfd = null
        workFile?.delete(); workFile = null
        pageSizes = emptyList()
    }

    suspend fun render(index: Int, widthPx: Int): Bitmap {
        val key = "$index@$widthPx"
        cache.get(key)?.let { return it }
        val bmp = lock.withLock {
            withContext(Dispatchers.IO) {
                val r = renderer ?: throw IllegalStateException("Documento chiuso")
                r.openPage(index).use { p ->
                    val h = (widthPx.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                    val b = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
                    b.eraseColor(android.graphics.Color.WHITE)
                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    b
                }
            }
        }
        cache.put(key, bmp)
        return bmp
    }

    /** Estrae il testo di tutte le pagine con il riquadro di ogni carattere. */
    suspend fun extractText(): List<PageText> = withContext(Dispatchers.IO) {
        val f = workFile ?: return@withContext emptyList()
        PDDocument.load(f).use { doc ->
            val n = doc.numberOfPages
            val sbs = List(n) { StringBuilder() }
            val rs = List(n) { ArrayList<RectF>() }
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    val p = currentPageNo - 1
                    if (textPositions == null || p < 0 || p >= n) return
                    for (tp in textPositions) {
                        val u = tp.unicode ?: continue
                        val h = if (tp.heightDir > 0f) tp.heightDir else tp.fontSizeInPt
                        val r = RectF(tp.xDirAdj, tp.yDirAdj - h, tp.xDirAdj + tp.widthDirAdj, tp.yDirAdj + h * 0.22f)
                        for (ch in u) { sbs[p].append(ch); rs[p].add(r) }
                    }
                    sbs[p].append(' ')      // separatore di parola
                    rs[p].add(RectF())
                }
            }
            stripper.sortByPosition = true
            stripper.getText(doc)
            List(n) { PageText(sbs[it].toString(), rs[it]) }
        }
    }

    /** Scrive segni e note testuali nel PDF e salva su [out]. */
    suspend fun save(marks: List<Mark>, notes: List<TextNote>, out: Uri) = withContext(Dispatchers.IO) {
        val f = workFile ?: error("Nessun documento aperto")
        PDDocument.load(f).use { doc ->
            for ((pageIndex, group) in marks.groupBy { it.page }) {
                val page = doc.getPage(pageIndex)
                val box = page.cropBox
                for (m in group) {
                    val subtype = when (m.type) {
                        MarkType.HIGHLIGHT -> PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                        MarkType.UNDERLINE -> PDAnnotationTextMarkup.SUB_TYPE_UNDERLINE
                        MarkType.STRIKE -> PDAnnotationTextMarkup.SUB_TYPE_STRIKEOUT
                    }
                    val ann = PDAnnotationTextMarkup(subtype)
                    val quads = FloatArray(m.rects.size * 8)
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                    m.rects.forEachIndexed { i, r ->
                        val x1 = box.lowerLeftX + r.left
                        val x2 = box.lowerLeftX + r.right
                        val yT = box.upperRightY - r.top
                        val yB = box.upperRightY - r.bottom
                        val q = i * 8
                        quads[q] = x1; quads[q + 1] = yT      // alto-sx
                        quads[q + 2] = x2; quads[q + 3] = yT  // alto-dx
                        quads[q + 4] = x1; quads[q + 5] = yB  // basso-sx
                        quads[q + 6] = x2; quads[q + 7] = yB  // basso-dx
                        minX = minOf(minX, x1); maxX = maxOf(maxX, x2)
                        minY = minOf(minY, yB); maxY = maxOf(maxY, yT)
                    }
                    ann.quadPoints = quads
                    ann.rectangle = PDRectangle(minX, minY, maxX - minX, maxY - minY)
                    val rgb = when (m.type) {
                        MarkType.HIGHLIGHT -> floatArrayOf(1f, 0.92f, 0.23f)
                        MarkType.UNDERLINE -> floatArrayOf(0.12f, 0.53f, 0.90f)
                        MarkType.STRIKE -> floatArrayOf(0.90f, 0.22f, 0.21f)
                    }
                    ann.color = PDColor(rgb, PDDeviceRGB.INSTANCE)
                    ann.constructAppearances()
                    page.annotations.add(ann)
                }
            }

            // Scrive le note sia come testo visibile sulla pagina che come commento PDF
            for ((pageIndex, group) in notes.groupBy { it.page }) {
                val page = doc.getPage(pageIndex)
                val box = page.cropBox
                PDPageContentStream(
                    doc,
                    page,
                    PDPageContentStream.AppendMode.APPEND,
                    true,
                    true
                ).use { cs ->
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                    cs.setNonStrokingColor(0.08f, 0.28f, 0.65f)
                    for (note in group) {
                        val pdfX = (box.lowerLeftX + note.x).coerceIn(box.lowerLeftX + 8f, box.upperRightX - 40f)
                        val pdfY = (box.upperRightY - note.y).coerceIn(box.lowerLeftY + 14f, box.upperRightY - 14f)
                        val lines = note.text.split("\n")
                        lines.forEachIndexed { lineIdx, line ->
                            val safe = sanitizeWinAnsi(line)
                            if (safe.isNotEmpty()) {
                                cs.beginText()
                                cs.newLineAtOffset(pdfX, pdfY - lineIdx * 14f)
                                cs.showText(safe)
                                cs.endText()
                            }
                        }

                        // Aggiunge anche un'annotazione sticky-note standard
                        val sticky = PDAnnotationText()
                        sticky.contents = note.text
                        sticky.titlePopup = "Nota PDF Studio"
                        sticky.rectangle = PDRectangle(pdfX, pdfY - 18f, 18f, 18f)
                        sticky.color = PDColor(floatArrayOf(1f, 0.85f, 0.2f), PDDeviceRGB.INSTANCE)
                        page.annotations.add(sticky)
                    }
                }
            }

            val os = context.contentResolver.openOutputStream(out, "wt") ?: error("Impossibile scrivere il file")
            os.use { doc.save(it) }
        }
    }

    private fun sanitizeWinAnsi(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            if (c.code in 32..255) sb.append(c) else sb.append('?')
        }
        return sb.toString()
    }
}
