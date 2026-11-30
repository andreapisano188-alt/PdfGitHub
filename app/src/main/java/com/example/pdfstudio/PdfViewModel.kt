package com.example.pdfstudio

import android.app.Application
import android.graphics.RectF
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

class PdfViewModel(app: Application) : AndroidViewModel(app) {

    val engine = PdfEngine(app)

    var fileName by mutableStateOf<String?>(null)
        private set
    var pageSizes by mutableStateOf<List<Pair<Float, Float>>>(emptyList())
        private set
    var texts by mutableStateOf<List<PageText>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var zoom by mutableFloatStateOf(1f)
        private set

    val marks = mutableStateListOf<Mark>()
    var selection by mutableStateOf<Selection?>(null)
        private set
    var selectedMarkId by mutableStateOf<Long?>(null)
        private set
    var hits by mutableStateOf<List<Hit>>(emptyList())
        private set
    var hitIndex by mutableIntStateOf(0)
        private set

    private var nextId = 1L
    private var openJob: Job? = null

    // ---------- apertura / salvataggio ----------
    fun open(uri: Uri) {
        openJob?.cancel()
        openJob = viewModelScope.launch {
            loading = true
            marks.clear(); selection = null; selectedMarkId = null
            hits = emptyList(); hitIndex = 0; texts = null; pageSizes = emptyList(); zoom = 1f
            try {
                engine.open(uri)
                pageSizes = engine.pageSizes
                fileName = queryName(uri)
            } catch (e: Exception) {
                message = "Impossibile aprire il PDF (${e.message ?: "errore"})"
                loading = false
                return@launch
            }
            loading = false
            try {
                texts = engine.extractText()
            } catch (e: Exception) {
                texts = emptyList()
                message = "Testo non disponibile: ricerca e selezione disattivate"
            }
        }
    }

    fun save(uri: Uri) {
        viewModelScope.launch {
            try {
                engine.save(marks.toList(), uri)
                message = "PDF salvato"
            } catch (e: Exception) {
                message = "Salvataggio non riuscito (${e.message ?: "errore"})"
            }
        }
    }

    private fun queryName(uri: Uri): String? = try {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) { null }

    // ---------- zoom ----------
    fun zoomBy(d: Float) { zoom = (zoom + d).coerceIn(1f, 2f) }

    // ---------- ricerca ----------
    fun search(q: String) {
        val t = texts ?: return
        viewModelScope.launch {
            val r = withContext(Dispatchers.Default) { searchPages(t, q) }
            hits = r
            hitIndex = 0
            if (r.isEmpty() && q.isNotBlank()) message = "Nessun risultato"
        }
    }

    fun moveHit(d: Int) {
        if (hits.isNotEmpty()) hitIndex = (hitIndex + d + hits.size) % hits.size
    }

    fun clearSearch() { hits = emptyList(); hitIndex = 0 }

    // ---------- selezione del testo ----------
    private fun nearest(pt: PageText, x: Float, y: Float): Int? {
        var best = -1
        var bestD = Float.MAX_VALUE
        pt.rects.forEachIndexed { i, r ->
            if (r.isEmpty) return@forEachIndexed
            val dx = max(max(r.left - x, x - r.right), 0f)
            val dy = max(max(r.top - y, y - r.bottom), 0f)
            val d = dx * dx + dy * dy * 4f
            if (d < bestD) { bestD = d; best = i }
        }
        return if (best >= 0) best else null
    }

    private fun makeSelection(pt: PageText, page: Int, aLo: Int, aHi: Int, focus: Int): Selection {
        val lo = min(aLo, focus)
        val hi = max(aHi, focus)
        return Selection(page, aLo, aHi, focus, mergeRects(pt.rects.subList(lo, hi + 1)))
    }

    /** Tocco lungo: seleziona la parola sotto il dito. */
    fun startSelection(page: Int, x: Float, y: Float) {
        val pt = texts?.getOrNull(page) ?: return
        val i = nearest(pt, x, y) ?: return
        var lo = i
        var hi = i
        while (lo > 0 && !pt.text[lo - 1].isWhitespace()) lo--
        while (hi < pt.text.length - 1 && !pt.text[hi + 1].isWhitespace()) hi++
        selectedMarkId = null
        selection = makeSelection(pt, page, lo, hi, i)
    }

    /** Trascinando, la selezione si estende. */
    fun extendSelection(page: Int, x: Float, y: Float) {
        val s = selection ?: return
        if (s.page != page) return
        val pt = texts?.getOrNull(page) ?: return
        val i = nearest(pt, x, y) ?: return
        selection = makeSelection(pt, page, s.anchorLo, s.anchorHi, i)
    }

    fun applySelection(type: MarkType) {
        val s = selection ?: return
        if (s.rects.isNotEmpty()) marks.add(Mark(nextId++, s.page, type, s.rects))
        selection = null
    }

    fun clearSelection() { selection = null; selectedMarkId = null }

    fun onTap(page: Int, x: Float, y: Float) {
        selection = null
        val m = marks.lastOrNull { mk ->
            mk.page == page && mk.rects.any { r -> RectF(r).apply { inset(-3f, -3f) }.contains(x, y) }
        }
        selectedMarkId = m?.id
    }

    fun removeSelectedMark() {
        val id = selectedMarkId ?: return
        marks.removeAll { it.id == id }
        selectedMarkId = null
    }

    override fun onCleared() {
        engine.close()
    }
}
