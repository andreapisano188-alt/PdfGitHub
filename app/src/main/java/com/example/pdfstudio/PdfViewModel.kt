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

enum class EditTool { NONE, HIGHLIGHT, UNDERLINE, STRIKE, NOTE }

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

    var activeTool by mutableStateOf(EditTool.NONE)
        private set

    val marks = mutableStateListOf<Mark>()
    val notes = mutableStateListOf<TextNote>()

    var selection by mutableStateOf<Selection?>(null)
        private set
    var selectedMarkId by mutableStateOf<Long?>(null)
        private set
    var selectedNoteId by mutableStateOf<Long?>(null)
        private set

    // Stato per il dialogo di creazione/modifica nota
    var pendingNoteTarget by mutableStateOf<Triple<Int, Float, Float>?>(null)
        private set
    var editingNote by mutableStateOf<TextNote?>(null)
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
            marks.clear(); notes.clear(); selection = null
            selectedMarkId = null; selectedNoteId = null
            pendingNoteTarget = null; editingNote = null
            activeTool = EditTool.NONE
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
                message = "Testo non selezionabile (PDF scansionato): puoi comunque aggiungere note e fare zoom"
            }
        }
    }

    fun save(uri: Uri) {
        viewModelScope.launch {
            try {
                engine.save(marks.toList(), notes.toList(), uri)
                message = "PDF salvato con annotazioni"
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

    // ---------- zoom (anche pinch-to-zoom con due dita) ----------
    fun setZoomClamped(newZoom: Float) {
        zoom = newZoom.coerceIn(1f, 3.5f)
    }

    fun zoomBy(d: Float) {
        setZoomClamped(zoom + d)
    }

    // ---------- strumenti ----------
    fun selectTool(tool: EditTool) {
        activeTool = if (activeTool == tool) EditTool.NONE else tool
        selection = null
        selectedMarkId = null
        selectedNoteId = null
    }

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
        return if (best >= 0 && bestD < 2500f) best else null
    }

    private fun makeSelection(pt: PageText, page: Int, aLo: Int, aHi: Int, focus: Int): Selection {
        val lo = min(aLo, focus)
        val hi = max(aHi, focus)
        return Selection(page, aLo, aHi, focus, mergeRects(pt.rects.subList(lo, hi + 1)))
    }

    /** Inizia selezione (sia con tocco lungo che trascinando subito se uno strumento testo è attivo). */
    fun startSelection(page: Int, x: Float, y: Float) {
        val pt = texts?.getOrNull(page) ?: return
        val i = nearest(pt, x, y) ?: return
        var lo = i
        var hi = i
        while (lo > 0 && !pt.text[lo - 1].isWhitespace()) lo--
        while (hi < pt.text.length - 1 && !pt.text[hi + 1].isWhitespace()) hi++
        selectedMarkId = null
        selectedNoteId = null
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

    /** Se è attivo Evidenzia/Sottolinea/Barra, applica subito al termine del trascinamento. */
    fun finishDragSelection() {
        val s = selection ?: return
        val autoType = when (activeTool) {
            EditTool.HIGHLIGHT -> MarkType.HIGHLIGHT
            EditTool.UNDERLINE -> MarkType.UNDERLINE
            EditTool.STRIKE -> MarkType.STRIKE
            else -> null
        }
        if (autoType != null) {
            if (s.rects.isNotEmpty()) marks.add(Mark(nextId++, s.page, autoType, s.rects))
            selection = null
        }
    }

    fun applySelection(type: MarkType) {
        val s = selection ?: return
        if (s.rects.isNotEmpty()) marks.add(Mark(nextId++, s.page, type, s.rects))
        selection = null
    }

    fun clearSelection() {
        selection = null
        selectedMarkId = null
        selectedNoteId = null
    }

    // ---------- tocco su pagina (aggiunta note o selezione annotazioni esistenti) ----------
    fun onTap(page: Int, x: Float, y: Float) {
        selection = null
        if (activeTool == EditTool.NOTE) {
            pendingNoteTarget = Triple(page, x, y)
            return
        }

        // Controlla se hai toccato una nota esistente
        val hitNote = notes.lastOrNull { n ->
            n.page == page && x in (n.x - 12f)..(n.x + 160f) && y in (n.y - 24f)..(n.y + 36f)
        }
        if (hitNote != null) {
            selectedNoteId = hitNote.id
            selectedMarkId = null
            return
        }

        // Controlla se hai toccato una sottolineatura / evidenziazione esistente
        val m = marks.lastOrNull { mk ->
            mk.page == page && mk.rects.any { r -> RectF(r).apply { inset(-6f, -6f) }.contains(x, y) }
        }
        selectedMarkId = m?.id
        selectedNoteId = null
    }

    fun confirmNewNote(text: String) {
        val target = pendingNoteTarget
        pendingNoteTarget = null
        val clean = text.trim()
        if (target != null && clean.isNotEmpty()) {
            notes.add(TextNote(nextId++, target.first, target.second, target.third, clean))
        }
    }

    fun dismissNewNote() {
        pendingNoteTarget = null
    }

    fun startEditSelectedNote() {
        val id = selectedNoteId ?: return
        editingNote = notes.firstOrNull { it.id == id }
    }

    fun confirmEditNote(newText: String) {
        val current = editingNote
        editingNote = null
        val clean = newText.trim()
        if (current != null && clean.isNotEmpty()) {
            val idx = notes.indexOfFirst { it.id == current.id }
            if (idx >= 0) notes[idx] = current.copy(text = clean)
        }
    }

    fun dismissEditNote() {
        editingNote = null
    }

    fun removeSelectedNote() {
        val id = selectedNoteId ?: return
        notes.removeAll { it.id == id }
        selectedNoteId = null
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
