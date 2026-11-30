package com.example.pdfstudio

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max

enum class MarkType { HIGHLIGHT, UNDERLINE, STRIKE }

/** Un segno (evidenziato / sottolineato / barrato). Coordinate in punti PDF, origine in alto a sinistra. */
data class Mark(val id: Long, val page: Int, val type: MarkType, val rects: List<RectF>)

/** Nota testuale aggiunta dall'utente su una pagina (x, y in punti PDF). */
data class TextNote(
    val id: Long,
    val page: Int,
    val x: Float,
    val y: Float,
    val text: String
)

/** Testo di una pagina: rects[i] è il riquadro del carattere text[i] (vuoto per gli spazi sintetici). */
class PageText(val text: String, val rects: List<RectF>)

data class Hit(val page: Int, val rects: List<RectF>)

data class Selection(
    val page: Int,
    val anchorLo: Int,
    val anchorHi: Int,
    val focus: Int,
    val rects: List<RectF>
)

/** Unisce i riquadri dei caratteri in un riquadro per riga. */
fun mergeRects(src: List<RectF>): List<RectF> {
    val out = ArrayList<RectF>()
    var cur: RectF? = null
    for (r in src) {
        if (r.isEmpty) continue
        val c = cur
        val sameLine = c != null &&
            abs((c.top + c.bottom) / 2f - (r.top + r.bottom) / 2f) < max(c.height(), r.height()) * 0.5f &&
            r.left < c.right + c.height() * 2f &&
            r.right > c.left - c.height() * 2f
        if (sameLine) {
            c!!.union(r)
        } else {
            val n = RectF(r)
            out.add(n)
            cur = n
        }
    }
    return out
}

/** Ricerca (senza distinzione maiuscole/minuscole) in tutte le pagine. */
fun searchPages(pages: List<PageText>, query: String): List<Hit> {
    val q = buildString { for (c in query.trim()) append(c.lowercaseChar()) }
        .replace(Regex("\\s+"), " ")
    if (q.isEmpty()) return emptyList()
    val hits = ArrayList<Hit>()
    pages.forEachIndexed { pi, pt ->
        val t = buildString { for (c in pt.text) append(c.lowercaseChar()) }
        var from = 0
        while (true) {
            val i = t.indexOf(q, from)
            if (i < 0) break
            hits.add(Hit(pi, mergeRects(pt.rects.subList(i, i + q.length))))
            from = i + q.length
        }
    }
    return hits
}
